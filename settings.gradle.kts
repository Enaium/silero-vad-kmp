pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
        maven("https://repo.maven.rtast.cn/releases")
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        google()
        mavenCentral()
        maven("https://repo.maven.rtast.cn/releases")
    }
}

rootProject.name = "silero-vad-kmp"

include(":examples:basic")
include(":examples:waveform")
include(":examples:waveform:android")
