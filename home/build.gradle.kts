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
        versionCode = 2
        versionName = "1.1"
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

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}
