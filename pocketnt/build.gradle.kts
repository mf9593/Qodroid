/*
 * PocketNT (user-mode NT kernel) embedded into Qodroid.
 * Vendored from https://github.com/everettjf/PocketNT v0.6.0 (GPL-3.0).
 */
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.pocketnt.app"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}
