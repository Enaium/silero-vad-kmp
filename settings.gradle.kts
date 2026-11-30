pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "silero-vad-kmp"

include(":examples:basic")
include(":examples:waveform")
include(":examples:waveform:android")
