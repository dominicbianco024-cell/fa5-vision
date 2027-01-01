plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.fa5.home"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.fa5.home"
        minSdk = 26
        targetSdk = 34
        versionCode = 12
        versionName = "3.3"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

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

    // Engine sound simulator (real-time audio, so it is native)
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    // The REDLINE gauge code (OBD client, dials, fonts) lives in ../redline and is compiled into this app.
    sourceSets {
        getByName("main") {
            java.srcDir("../redline/src/main/java")
            assets.srcDir("../redline/src/main/assets")
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}
