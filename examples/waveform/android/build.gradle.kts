plugins {
    alias(libs.plugins.android.application)
}

// The application that runs the waveform example on Android.
//
// There is nothing native to build here: the KMP module it depends on uses the
// JVM APIs of every dependency, and imgui-kmp/sdl-kmp ship their per-ABI JNI
// libraries inside their AARs. The activity is an SDLActivity subclass that
// replaces SDL's native entry point with the shared Kotlin one, so SDL's Java
// layer (surface, input, lifecycle) still drives the window.
android {
    namespace = "cn.enaium.silero.vad.examples.waveform.android"
    compileSdk = 37

    defaultConfig {
        applicationId = "cn.enaium.silero.vad.examples.waveform.android"
        // SDL3 needs 24; AudioRecord/AudioTrack, the capture and playback
        // backend of audio-io-kmp on Android, are older still.
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        // Each ABI costs ~55 MB of JNI libraries (imgui-kmp ships them with
        // their debug info), so the APK carries the two a device or an emulator
        // actually runs. Add ABIs here for older 32 bit hardware.
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Local device runs: sign the release APK with the debug keystore so
            // it installs without a release key.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    implementation(project(":examples:waveform"))

    // SDL's own Android Java layer (org.libsdl.app.SDLActivity) plus the
    // per-ABI libsdl_jni.so the Kotlin bindings and the ImGui SDL backend run
    // through. imgui-kmp only reaches it at runtime, so the activity this
    // module declares has to depend on it directly.
    implementation(libs.sdl.kmp.android.jvm)
}
