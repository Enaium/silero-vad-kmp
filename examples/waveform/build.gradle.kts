@file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)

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

    // ==================== Wasm (browser) ====================
    // The same UI and pipeline run in the browser: SDL, imgui and the audio
    // backend come from their npm glue packages, and the model runs on
    // onnxruntime-web. Nothing blocks there, so the frame loop is driven from
    // requestAnimationFrame instead of the blocking loop of the other targets.
    wasmJs {
        binaries.executable()
        browser {
            commonWebpackConfig {
                outputFileName = "waveform.js"
            }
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

        // The frame driver blocks on every target off the browser.
        val blockingMain = create("blockingMain")
        blockingMain.dependsOn(getByName("commonMain"))
        listOf("jvmMain", "androidMain", "nativeMain").forEach {
            getByName(it).dependsOn(blockingMain)
        }

        getByName("commonMain") {
            dependencies {
                implementation(project(":"))

                // Dear ImGui + ImPlot bindings and the SDL3 window/renderer
                // they are driven from; audio-io-kmp captures and plays the PCM.
                implementation(libs.imgui.kmp)
                implementation(libs.sdl.kmp)
                implementation(libs.audio.io.kmp)
                implementation(libs.kotlinx.coroutines.core)
            }
        }

        getByName("wasmJsMain") {
            dependencies {
                implementation(libs.kotlinx.browser)

                // The browser runtimes: the Emscripten SDL/imgui modules, the
                // Web Audio glue and the model's onnxruntime-web.
                implementation(npm("@enaium/sdl-kmp", "1.0.14-fixed.3.4.18"))
                implementation(npm("@enaium/imgui-kmp", "1.0.18-fixed.1.93.1"))
                implementation(npm("@enaium/audio-io-kmp", "1.1.1"))
                implementation(npm("onnxruntime-web", "1.31.1"))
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

// ==================== Browser assets ====================
// The Kotlin/Wasm module only carries the bindings: SDL3, Dear ImGui and the
// Web Audio glue are Emscripten/JS modules the page loads first. Their npm
// packages are installed by the JS toolchain into the root build directory, so
// they are copied next to the page that `wasmJsBrowserDevelopmentRun` serves.
val copyWasmAssets by tasks.registering {
    description = "Copies the SDL, imgui and audio-io web runtimes next to the page."
    dependsOn(":kotlinWasmNpmInstall")
    // The JS toolchain installs the npm dependencies of every project into the
    // root build directory.
    val sdlAssets = rootProject.layout.buildDirectory.dir("wasm/node_modules/@enaium/sdl-kmp")
    val imguiAssets = rootProject.layout.buildDirectory.dir("wasm/node_modules/@enaium/imgui-kmp")
    val audioAssets = rootProject.layout.buildDirectory.dir("wasm/node_modules/@enaium/audio-io-kmp")
    val output = layout.buildDirectory.dir("generated/wasmResources")
    outputs.dir(output)
    doLast {
        val dir = output.get().asFile
        dir.deleteRecursively()
        dir.mkdirs()
        listOf(sdlAssets, imguiAssets, audioAssets).forEach { assets ->
            copy {
                from(assets)
                into(dir)
            }
        }
    }
}

tasks.named<ProcessResources>("wasmJsProcessResources") {
    dependsOn(copyWasmAssets)
    from(copyWasmAssets)
}

// ==================== Native: the Windows runtime library ====================
// macOS and Linux link the runtime statically (onnxruntime-kmp's cinterop klib
// embeds it); only Windows ships a DLL, which has to be on the linker path and
// next to the produced executable.
val nativeRuntimeLib = mapOf(
    "mingwX64" to libs.onnxruntime.lib.mingwx64,
)

kotlin.targets.withType<KotlinNativeTarget>().configureEach {
    val targetName = name
    val artifact = nativeRuntimeLib[targetName] ?: return@configureEach
    val file = "onnxruntime.dll"

    val libDir = layout.buildDirectory.dir("onnxruntime-lib-$targetName").get().asFile
    val extractTask = tasks.register("extractRuntimeLib_$targetName") {
        group = "onnxruntime"
        description = "Extracts the $targetName onnxruntime.dll from the published artifact."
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
            description = "Copies onnxruntime.dll next to the $targetName executable."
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
