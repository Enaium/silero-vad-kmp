import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.android.kmp.library)
}

kotlin {
    // ==================== JVM desktop ====================
    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
    }

    // ==================== Android ====================
    android {
        namespace = "cn.enaium.silero.vad.examples.basic"
        compileSdk = 37
        minSdk = 24

        compilations.configureEach {
            compileTaskProvider.configure {
                compilerOptions {
                    jvmTarget.set(JvmTarget.JVM_21)
                }
            }
        }
    }

    // ==================== macOS native (AVAudioEngine) ====================
    macosArm64()

    macosArm64().binaries.executable {
        entryPoint = "cn.enaium.silero.vad.examples.basic.main"
    }

    sourceSets {
        // The default hierarchy template is disabled project-wide, so the
        // shared native source set is wired up manually.
        val nativeMain = create("nativeMain")
        nativeMain.dependsOn(getByName("commonMain"))
        getByName("macosArm64Main").dependsOn(nativeMain)
        // Shared Compose UI; only the microphone reader differs per platform.
        getByName("commonMain") {
            dependencies {
                implementation(project(":"))
                implementation(compose.runtime)
                implementation(compose.foundation)
                implementation(compose.material3)
                implementation(compose.ui)
                implementation(libs.kotlinx.coroutines.core)
            }
        }

        getByName("jvmMain") {
            dependencies {
                implementation(compose.desktop.currentOs)
            }
        }

        getByName("androidMain") {
            dependencies {
                implementation(libs.androidx.activity.compose)
            }
        }
    }
}

compose.desktop {
    application {
        mainClass = "cn.enaium.silero.vad.examples.basic.MainKt"
    }
}
