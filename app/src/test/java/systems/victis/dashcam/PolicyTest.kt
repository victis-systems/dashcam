package systems.victis.dashcam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyTest {
    @Test fun bufferSegments() {
        assertEquals(20, Policy.segmentsFor(10, 30))
        assertEquals(6, Policy.segmentsFor(3, 30))
        assertEquals(1, Policy.segmentsFor(0, 30))
        assertEquals(4, Policy.segmentsFor(1, 16)) // rounds up, never keeps less than asked
    }

    @Test fun pruneKeepsNewestAndProtected() {
        val spans = (0 until 10).map { Span(it * 30_000L, (it + 1) * 30_000L) }
        assertEquals(spans.take(6), Policy.toPrune(spans, 4, emptyList()))
        // A save from 50 s to 100 s still needs files 1, 2 and 3.
        val left = Policy.toPrune(spans, 4, listOf(50_000L to 100_000L))
        assertEquals(listOf(spans[0], spans[4], spans[5]), left)
        assertTrue(Policy.toPrune(spans.take(3), 4, emptyList()).isEmpty())
    }

    @Test fun overlapEdges() {
        val s = Span(1000, 2000)
        assertTrue(s.overlaps(1500, 1600))
        assertTrue(s.overlaps(0, 1001))
        assertTrue(!s.overlaps(2000, 3000)) // ends exactly where the window starts
        assertTrue(!s.overlaps(0, 1000))
    }

    @Test fun saveWindow() {
        assertEquals(40_000L to 130_000L, Policy.window(100_000, 60, 30))
        assertEquals(0L to 100_000L, Policy.window(100_000, -1, 0))
    }

    @Test fun gForce() {
        assertEquals(0f, Policy.gForce(0f, 9.80665f, 0f), 0.001f)
        assertEquals(3f, Policy.gForce(0f, 4 * 9.80665f, 0f), 0.001f)
        assertEquals(1f, Policy.gForce(0f, 0f, 0f), 0.001f) // free fall counts too
        assertTrue(Policy.gForce(0f, 45f, 0f) >= Bump.NORMAL.g)
        assertTrue(Policy.gForce(3f, 9.8f, 1f) < Bump.HIGH.g) // a pothole-sized wobble doesn't save
    }

    @Test fun sizes() {
        val cam = listOf(4000 to 3000, 1920 to 1080, 1440 to 1080, 1280 to 720, 640 to 480)
        assertEquals(1920 to 1080, Policy.pickSize(cam, 1080))
        assertEquals(1280 to 720, Policy.pickSize(cam, 720))
        assertEquals(1280 to 720, Policy.pickSize(cam, 1080) { w, _ -> w <= 1280 })
        assertEquals(640 to 480, Policy.pickSize(listOf(640 to 480, 320 to 240), 1080))
        assertEquals(320 to 240, Policy.pickSize(listOf(4000 to 3000, 320 to 240), 1080))
    }

    @Test fun words() {
        assertEquals("45 s", Policy.duration(45_000))
        assertEquals("2 min", Policy.duration(120_000))
        assertEquals("1 min 30 s", Policy.duration(90_000))
        assertEquals("Everything in the buffer", Policy.beforeLabel(-1))
        assertEquals(90, Policy.megabytesPerMinute(1080))
        assertEquals("2026-12-06_07-05-09", Policy.folderName(java.util.GregorianCalendar(2026, 11, 6, 7, 5, 9).timeInMillis))
    }
}
