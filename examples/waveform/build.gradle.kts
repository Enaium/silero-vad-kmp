import java.io.File
import java.util.zip.ZipFile
import org.gradle.internal.os.OperatingSystem
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.Executable
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBinary

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
}

/** Entry point of the native executables (the package qualified `main`). */
val WAVEFORM_ENTRY_POINT = "cn.enaium.silero.vad.examples.waveform.main"

kotlin {
    // ==================== JVM desktop ====================
    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
        mainRun {
            mainClass = "cn.enaium.silero.vad.examples.waveform.Main_jvmKt"
        }
    }

    // ==================== Native (desktop only) ====================
    // The same target set the library publishes: silero-vad-kmp, imgui-kmp,
    // sdl-kmp and audio-io-kmp all ship a klib for these, so the shared UI
    // source also links into a standalone executable on each of them.
    listOf(macosArm64(), macosX64(), linuxX64(), mingwX64()).forEach { target ->
        target.binaries.executable {
            entryPoint = WAVEFORM_ENTRY_POINT
        }
    }

    // ==================== Android ====================
    // On Android every dependency is used through its JVM API (imgui-kmp and
    // sdl-kmp ship per-ABI JNI libraries in their AARs, audio-io-kmp uses
    // AudioRecord/AudioTrack and silero-vad-kmp onnxruntime-android), so the
    // target shares the whole UI and only the entry point differs: the APK in
    // :examples:waveform:android hosts the SDL activity that calls
    // runWaveformExample().
    android {
        namespace = "cn.enaium.silero.vad.examples.waveform"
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

    sourceSets {
        // The default hierarchy template is disabled project-wide, so the
        // shared native source set is wired up manually.
        val nativeMain = create("nativeMain")
        nativeMain.dependsOn(getByName("commonMain"))
        listOf("macosArm64Main", "macosX64Main", "linuxX64Main", "mingwX64Main").forEach {
            getByName(it).dependsOn(nativeMain)
        }

        getByName("commonMain") {
            dependencies {
                implementation(project(":"))

                // Dear ImGui + ImPlot bindings and the SDL3 window/renderer
                // they are driven from; audio-io-kmp captures and plays the PCM.
                implementation(libs.imgui.kmp)
                implementation(libs.sdl.kmp)
                implementation(libs.audio.io.kmp)
            }
        }
    }
}

// SDL has to own the first thread on macOS, otherwise video driver init fails
// with "No available video device". Mirrors the imgui-kmp examples.
// --enable-native-access silences the JNI warnings on JDK 24+.
// Native executables need none of this: their main already runs on the thread
// SDL owns.
tasks.withType<JavaExec>().configureEach {
    if (OperatingSystem.current().isMacOsX) {
        jvmArgs("--enable-native-access=ALL-UNNAMED", "-XstartOnFirstThread")
    }
}

// ==================== Native: ship libonnxruntime next to binaries ====================
// The silero-vad-kmp klib links against -lonnxruntime, so the matching
// prebuilt shared library has to be on the linker path, and (through the
// @loader_path / $ORIGIN rpath the klib embeds) next to the produced
// executable at run time.
val nativeRuntimeLib = mapOf(
    "macosArm64" to libs.onnxruntime.lib.macosarm64,
    "macosX64" to libs.onnxruntime.lib.macosx64,
    "linuxX64" to libs.onnxruntime.lib.linuxx64,
    "mingwX64" to libs.onnxruntime.lib.mingwx64,
)

/** Versioned file the published artifact carries. */
val runtimeFile = mapOf(
    "macosArm64" to "libonnxruntime.1.dylib",
    "macosX64" to "libonnxruntime.1.23.2.dylib",
    "linuxX64" to "libonnxruntime.so.1",
    "mingwX64" to "onnxruntime.dll",
)

/** Name the linker (and the dynamic loader) looks for. */
val runtimeLinkerName = mapOf(
    "macosArm64" to "libonnxruntime.dylib",
    "macosX64" to "libonnxruntime.dylib",
    "linuxX64" to "libonnxruntime.so",
    "mingwX64" to "onnxruntime.dll",
)

kotlin.targets.withType<KotlinNativeTarget>().configureEach {
    val targetName = name
    val artifact = nativeRuntimeLib[targetName] ?: return@configureEach
    val file = runtimeFile.getValue(targetName)
    val linkerName = runtimeLinkerName.getValue(targetName)

    val libDir = layout.buildDirectory.dir("onnxruntime-lib-$targetName").get().asFile
    val extractTask = tasks.register("extractRuntimeLib_$targetName") {
        group = "onnxruntime"
        description = "Extracts the $targetName libonnxruntime from the published artifact."
        outputs.dir(libDir)
        doLast {
            libDir.mkdirs()
            val libJar = configurations.detachedConfiguration(
                dependencies.create(artifact.get().toString())
            ).resolve().single()
            ZipFile(libJar).use { zip ->
                val entry = zip.entries().asSequence().first {
                    !it.isDirectory && it.name.endsWith("/$file")
                }
                zip.getInputStream(entry).use { input ->
                    File(libDir, file).outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
            }
            // The linker looks for the unversioned name, which the published
            // artifact only carries versioned.
            if (linkerName != file) {
                File(libDir, file).copyTo(File(libDir, linkerName), overwrite = true)
            }
        }
    }

    binaries.withType<NativeBinary>().configureEach {
        linkerOpts("-L${libDir.absolutePath}", "-lonnxruntime")
        linkTaskProvider.get().dependsOn(extractTask)
    }

    // The embedded rpath only finds the shared library next to the binary, so
    // it is copied there after every (re)link, ahead of the run tasks the
    // Kotlin plugin registers for each executable (run<Binary><Target>).
    binaries.withType<Executable>().configureEach {
        val binaryName = name
        val copyTask = tasks.register("copyRuntimeLibExec_${targetName}_$binaryName") {
            group = "onnxruntime"
            description = "Copies libonnxruntime next to the $targetName executable."
            dependsOn(linkTaskProvider)
            outputs.upToDateWhen { false }
            doLast {
                val destination = File(outputFile.parentFile, file)
                destination.delete()
                File(libDir, file).copyTo(destination)
            }
        }
        val runTaskName = "run${binaryName.replaceFirstChar { it.uppercase() }}" +
            targetName.replaceFirstChar { it.uppercase() }
        tasks.matching { it.name == runTaskName }.configureEach { dependsOn(copyTask) }
    }
}
