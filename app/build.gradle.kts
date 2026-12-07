import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "systems.victis.dashcam"
    compileSdk = 35

    defaultConfig {
        applicationId = "systems.victis.dashcam"
        // Android 8: old phones are what most people turn into a dashcam.
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    // Release signing with the Victis key, on the build computer only. The keystore and its passwords never go in git:
    // they come from the file named by the VICTIS_KEYSTORE_PROPERTIES environment variable (storeFile, storePassword,
    // keyAlias, keyPassword; storeFile relative to that file). Without it the release build is unsigned.
    val keystorePropsPath = System.getenv("VICTIS_KEYSTORE_PROPERTIES")
    if (!keystorePropsPath.isNullOrEmpty()) {
        val propsFile = file(keystorePropsPath)
        if (!propsFile.exists()) throw GradleException("VICTIS_KEYSTORE_PROPERTIES points to $propsFile, which doesn't exist.")
        val props = Properties()
        propsFile.inputStream().use { props.load(it) }
        val missing = listOf("storeFile", "storePassword", "keyAlias", "keyPassword").filter { props.getProperty(it).isNullOrEmpty() }
        if (missing.isNotEmpty()) throw GradleException("$propsFile is missing: ${missing.joinToString(", ")}")
        val store = propsFile.parentFile.toPath().resolve(props.getProperty("storeFile")).toFile()
        if (!store.exists()) throw GradleException("The keystore named in $propsFile doesn't exist: $store")
        signingConfigs {
            create("release") {
                storeFile = store
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("release")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // Reproducible builds for F-Droid: no build time or dependency blob baked into the APK.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // Framework only: no AndroidX, no Google libraries, no libraries at all.
    testImplementation("junit:junit:4.13.2")
}
