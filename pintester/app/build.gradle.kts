plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.picoflasher.pintester"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.picoflasher.pintester"
        minSdk = 23
        targetSdk = 34
        // GitHub passes in its build number, so the app and its bundled firmware share one version (1.0.<number>).
        val build = (project.findProperty("buildNumber") as String?)?.toIntOrNull() ?: 1
        versionCode = build
        versionName = "1.0.$build"
    }

    // The same fixed key as Pico Flasher (kept in the repo), so updates install over the old app.
    signingConfigs {
        getByName("debug") {
            storeFile = file("../../app/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

// The tester firmware goes in src/main/assets/ (pintester.uf2 + pintester.uf2.version), written by the GitHub
// build from firmware/pintester. No third-party libraries.
