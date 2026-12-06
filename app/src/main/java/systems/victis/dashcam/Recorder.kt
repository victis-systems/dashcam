package systems.victis.dashcam

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.view.Surface
import java.io.File

/**
 * Camera -> H.264 encoder -> MP4 files, one file per segment.
 * The encoder runs without stopping; every [segmentMs] it waits for the next key frame and starts a new
 * file there, so no frame is lost between files and every file plays on its own.
 * Everything runs on one background thread.
 */
class Recorder(
    private val context: Context,
    private val store: ClipStore,
    private val quality: Int,
    private val segmentMs: Long,
    private val displayRotation: Int,
    private val listener: Listener,
) {
    interface Listener {
        fun onStarted(width: Int, height: Int)
        fun onSegmentFinished(file: File)
        fun onStopped()
        fun onError(message: String)
    }

    private val thread = HandlerThread("dashcam-recorder").apply { start() }
    private val handler = Handler(thread.looper)

    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var codec: MediaCodec? = null
    private var input: Surface? = null
    private var preview: Surface? = null
    private var format: MediaFormat? = null
    private var orientation = 0
    private var fpsRange: Range<Int>? = null

    private var muxer: MediaMuxer? = null
    private var track = -1
    private var file: File? = null
    private var segFirstUs = -1L
    private var samples = 0
    private var syncAsked = false

    @Volatile var width = 0; private set
    @Volatile var height = 0; private set
    @Volatile var stopping = false; private set
    @Volatile private var stopped = false

    /** The file being written right now (not finished yet). */
    @Volatile var writing: File? = null; private set

    fun start() = handler.post { try { open() } catch (e: Exception) { fail("Couldn't start the camera: ${e.message}") } }

    /** Shows the camera on screen while the app is open. Null takes it away; recording carries on. */
    fun setPreview(surface: Surface?) = handler.post {
        preview = surface
        if (camera != null && !stopping) makeSession()
    }

    /** Stops cleanly: the last file is finished so it plays. */
    fun stop() = handler.post {
        if (stopping) return@post
        stopping = true
        try { session?.close() } catch (_: Exception) {}
        session = null
        try { camera?.close() } catch (_: Exception) {}
        camera = null
        val c = codec
        if (c == null) { finishUp(); return@post }
        try { c.signalEndOfInputStream() } catch (_: Exception) { finishUp(); return@post }
        // If the encoder never sends its end-of-stream, finish anyway.
        handler.postDelayed({ finishUp() }, 3000)
    }

    @SuppressLint("MissingPermission")
    private fun open() {
        val cm = context.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_BACK
        } ?: cm.cameraIdList.firstOrNull() ?: return fail("This phone has no camera the app can use.")
        val ch = cm.getCameraCharacteristics(id)
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return fail("The camera gave no video sizes.")
        val sizes = map.getOutputSizes(MediaRecorder::class.java)?.map { it.width to it.height } ?: emptyList()
        val caps = encoderCaps()
        val size = Policy.pickSize(sizes, quality) { w, h -> caps?.isSizeSupported(w, h) ?: true }
            ?: return fail("The camera has no size the video encoder can take.")
        width = size.first; height = size.second
        val sensor = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        orientation = (sensor - displayRotation + 360) % 360
        fpsRange = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.filter { it.upper <= 30 }?.maxWithOrNull(compareBy<Range<Int>>({ it.upper }, { it.lower }))

        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, Policy.bitrate(quality))
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        c.setCallback(callback, handler)
        c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        input = c.createInputSurface()
        c.start()
        codec = c

        cm.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(cam: CameraDevice) {
                if (stopping) { cam.close(); return }
                camera = cam
                makeSession()
                listener.onStarted(width, height)
            }
            override fun onDisconnected(cam: CameraDevice) {
                cam.close(); camera = null
                if (!stopping) { listener.onError("Another app took the camera, so recording stopped."); stop() }
            }
            override fun onError(cam: CameraDevice, error: Int) {
                cam.close(); camera = null
                if (!stopping) { listener.onError("The camera stopped working (error $error)."); stop() }
            }
        }, handler)
    }

    @Suppress("DEPRECATION")
    private fun makeSession() {
        val cam = camera ?: return
        val enc = input ?: return
        try { session?.close() } catch (_: Exception) {}
        session = null
        val targets = listOfNotNull(enc, preview?.takeIf { it.isValid })
        try {
            cam.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (camera == null || stopping) { s.close(); return }
                    session = s
                    try {
                        val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                            targets.forEach { addTarget(it) }
                            set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                            fpsRange?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
                        }
                        s.setRepeatingRequest(req.build(), null, handler)
                    } catch (e: Exception) {
                        Log.w(TAG, "repeating request failed", e)
                        if (preview != null) { preview = null; makeSession() } else fail("The camera wouldn't stream video.")
                    }
                }
                override fun onConfigureFailed(s: CameraCaptureSession) {
                    // Some phones can't show a preview and record at the same size. Record without it.
                    if (preview != null) { preview = null; makeSession() } else fail("The camera wouldn't start a video session.")
                }
            }, handler)
        } catch (e: Exception) {
            if (preview != null) { preview = null; makeSession() } else fail("The camera wouldn't start: ${e.message}")
        }
    }

    private val callback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(c: MediaCodec, index: Int) {}

        override fun onOutputFormatChanged(c: MediaCodec, f: MediaFormat) {
            format = f
        }

        override fun onOutputBufferAvailable(c: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            try {
                val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                val config = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                val key = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                if (!config && info.size > 0 && format != null) {
                    val t = info.presentationTimeUs
                    if (muxer != null && segFirstUs >= 0) {
                        val age = t - segFirstUs
                        if (!syncAsked && age >= segmentMs * 1000 - 1_000_000) {
                            syncAsked = true
                            c.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
                        }
                        if (key && age >= segmentMs * 1000) closeSegment()
                    }
                    if (muxer == null && key) openSegment()
                    val m = muxer
                    if (m != null) {
                        val buf = c.getOutputBuffer(index)
                        if (buf != null) {
                            if (segFirstUs < 0) segFirstUs = t
                            m.writeSampleData(track, buf, info)
                            samples++
                        }
                    } else if (!key) {
                        c.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
                    }
                }
                c.releaseOutputBuffer(index, false)
                if (eos) handler.post { finishUp() }
            } catch (e: Exception) {
                Log.w(TAG, "encoder output", e)
                fail("Recording stopped: ${e.message}")
            }
        }

        override fun onError(c: MediaCodec, e: MediaCodec.CodecException) {
            fail("The video encoder stopped: ${e.diagnosticInfo}")
        }
    }

    private fun openSegment() {
        val f = store.newSegment(System.currentTimeMillis())
        val m = MediaMuxer(f.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        m.setOrientationHint(orientation)
        track = m.addTrack(format!!)
        m.start()
        muxer = m; file = f; writing = f
        segFirstUs = -1; samples = 0; syncAsked = false
    }

    private fun closeSegment() {
        val m = muxer ?: return
        val f = file
        muxer = null; file = null; writing = null
        var ok = samples > 0
        try { m.stop() } catch (e: Exception) { ok = false }
        try { m.release() } catch (_: Exception) {}
        if (f != null) {
            if (ok) listener.onSegmentFinished(f) else f.delete()
        }
    }

    private fun finishUp() {
        if (stopped) return
        stopped = true
        closeSegment()
        try { codec?.stop() } catch (_: Exception) {}
        try { codec?.release() } catch (_: Exception) {}
        codec = null
        try { input?.release() } catch (_: Exception) {}
        input = null
        listener.onStopped()
        thread.quitSafely()
    }

    private fun fail(message: String) {
        Log.w(TAG, message)
        if (!stopping) listener.onError(message)
        if (!stopping) stop() else finishUp()
    }

    private fun encoderCaps(): MediaCodecInfo.VideoCapabilities? = try {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .firstOrNull { it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
            ?.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)?.videoCapabilities
    } catch (_: Exception) { null }

    companion object { private const val TAG = "Dashcam" }
}
