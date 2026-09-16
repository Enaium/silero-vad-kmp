import java.io.File
import java.util.zip.ZipFile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.Executable
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBinary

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

// ==================== macOS native: libonnxruntime ====================
// The silero-vad-kmp klib links against -lonnxruntime, so the matching
// prebuilt library must be on the linker path, and (via @loader_path) next to
// the produced executable at run time.
val nativeRuntimeLib = mapOf(
    "macosArm64" to libs.onnxruntime.lib.macosarm64,
)
val runtimeFile = mapOf(
    "macosArm64" to "libonnxruntime.1.dylib",
)

kotlin.targets.withType<KotlinNativeTarget>().configureEach {
    val targetName = name
    if (!nativeRuntimeLib.containsKey(targetName)) return@configureEach

    val libDir = layout.buildDirectory.dir("onnxruntime-lib-$targetName").get().asFile
    val extractTask = tasks.register("extractRuntimeLib_$targetName") {
        group = "onnxruntime"
        outputs.dir(libDir)
        doLast {
            libDir.mkdirs()
            val libJar = configurations.detachedConfiguration(
                dependencies.create(nativeRuntimeLib.getValue(targetName).get().toString())
            ).resolve().single()
            ZipFile(libJar).use { zip ->
                val entry = zip.entries().asSequence().first {
                    !it.isDirectory && it.name.endsWith("/${runtimeFile.getValue(targetName)}")
                }
                zip.getInputStream(entry).use { input ->
                    File(libDir, runtimeFile.getValue(targetName)).outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
            }
            // The linker looks for the unversioned name, which the published
            // jar only carries versioned.
            File(libDir, runtimeFile.getValue(targetName)).copyTo(
                File(libDir, "libonnxruntime.dylib"),
                overwrite = true
            )
        }
    }

    binaries.withType<NativeBinary>().configureEach {
        linkerOpts("-L${libDir.absolutePath}", "-lonnxruntime")
        linkTaskProvider.get().dependsOn(extractTask)
    }

    binaries.withType<Executable>().configureEach {
        val binaryName = name
        val copyTask = tasks.register("copyRuntimeLibExec_${targetName}_$binaryName") {
            group = "onnxruntime"
            dependsOn(linkTaskProvider)
            outputs.upToDateWhen { false }
            doLast {
                val dest = File(outputFile.parentFile, runtimeFile.getValue(targetName))
                dest.delete()
                File(libDir, runtimeFile.getValue(targetName)).copyTo(dest)
            }
        }
        // The Kotlin plugin registers run<Binary><Target> for every
        // executable; without the copy in front of it the binary cannot find
        // the library its @loader_path rpath points at.
        val runTaskName = "run${binaryName.replaceFirstChar { it.uppercase() }}" +
            targetName.replaceFirstChar { it.uppercase() }
        tasks.matching { it.name == runTaskName }.configureEach { dependsOn(copyTask) }
    }
}
