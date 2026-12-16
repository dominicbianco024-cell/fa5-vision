plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.fa5.vision"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.fa5.vision"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "1.1"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    // CI sets FA5_KEYSTORE (a key kept in the private Actions cache); local builds use the debug key.
    val ksPath = System.getenv("FA5_KEYSTORE")
    if (ksPath != null) {
        signingConfigs {
            create("fa5") {
                storeFile = file(ksPath)
                storePassword = "fa5vision"
                keyAlias = "fa5"
                keyPassword = "fa5vision"
            }
        }
    }

    buildTypes {
        debug { isMinifyEnabled = false }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (ksPath != null) "fa5" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    androidResources { noCompress.add("onnx") }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-exoplayer-rtsp:1.4.1")
}
