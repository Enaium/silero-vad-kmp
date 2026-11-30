@file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)

import java.io.File
import java.util.zip.ZipFile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBinary
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeLink

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.maven.publish)
    alias(libs.plugins.embedresource)
}

group = "cn.enaium"
version = "1.0.1-fixed.6.3.0"

kotlin {
    // ==================== JVM ====================
    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
        testRuns["test"].executionTask.configure {
            useJUnitPlatform()
        }
    }

    // ==================== Android ====================
    android {
        namespace = "cn.enaium.silero"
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

    // ==================== Wasm (browser) ====================
    // onnxruntime-kmp's web backend, the embedded model and the whole API are
    // plain Kotlin; only the blocking wrappers are missing there, which is why
    // the web entry points are the suspend ones (SileroVad.create,
    // isSpeechAsync).
    wasmJs {
        browser()
    }

    // ==================== Native (desktop only) ====================
    macosArm64()
    macosX64()

    linuxX64()

    mingwX64()

    // ==================== Source sets ====================
    sourceSets {
        getByName("commonMain") {
            dependencies {
                api(libs.onnxruntime.kmp)
                // onnxruntime-kmp creates sessions and runs them through suspend
                // functions (its JS/wasm targets need that); the library keeps a
                // blocking API and bridges the two calls with runBlocking.
                implementation(libs.kotlinx.coroutines.core)
            }
        }

        // runBlocking is available everywhere except the browser, so the
        // blocking wrappers live in one source set shared by those targets.
        val blockingMain = create("blockingMain")
        blockingMain.dependsOn(getByName("commonMain"))
        listOf(
            "jvmMain",
            "androidMain",
            "macosArm64Main",
            "macosX64Main",
            "linuxX64Main",
            "mingwX64Main",
        ).forEach { getByName(it).dependsOn(blockingMain) }

        getByName("commonTest") {
            dependencies {
                implementation(libs.kotlin.test)
            }
        }

        getByName("jvmTest") {
            dependencies {
                implementation(libs.junit.jupiter)
                runtimeOnly(libs.junit.platform.launcher)
            }
        }
    }
}

// ==================== embed-resource ====================
// The ONNX model is embedded into the Kotlin sources of the library: the
// plugin compresses everything below src/commonMain/resources, generates the
// `Resources` facade in this package, and adds the runtime that decodes it, so
// a consumer never reads the model from a file system, a classpath or a
// platform bundle - and nothing outside Maven Central is needed to build it.
embedres {
    packageName.set("cn.enaium.silero.vad.model")
    // Uncompressed on purpose: the runtime's pure Kotlin inflater - the one
    // every target without a platform inflater uses, i.e. Kotlin/Native -
    // rejects the zlib stream the plugin's compressor produces for a payload
    // this size once the library is consumed as a klib, with "invalid embedded
    // resource data: code length repeat without a previous length". The JVM
    // target never sees it, because it inflates with java.util.zip. Storing the
    // model as it is skips the inflater everywhere; the klib grows by about
    // 2 MB of Base64, which a model that is embedded anyway can carry.
    compression {
        enabled.set(false)
    }
}

// ==================== Native: the Windows runtime library ====================
// macOS and Linux link the runtime statically - onnxruntime-kmp's cinterop klib
// embeds it - so those binaries are self-contained. Windows ships a DLL, which
// has to be on the linker path and, through the rpath the klib embeds, next to
// the produced binary at run time.
val nativeRuntimeLib = mapOf(
    "mingwX64" to libs.onnxruntime.lib.mingwx64,
)

kotlin.targets.withType<KotlinNativeTarget>().configureEach {
    val targetName = name
    val artifact = nativeRuntimeLib[targetName] ?: return@configureEach
    val runtimeFile = "onnxruntime.dll"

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
                    !it.isDirectory && it.name.endsWith("/$runtimeFile")
                }
                zip.getInputStream(entry).use { input ->
                    File(libDir, runtimeFile).outputStream().use { output ->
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

    // The DLL has to sit next to the test binary for the loader to find it.
    val capitalized = targetName.replaceFirstChar { it.uppercase() }
    val linkTask = tasks.named<KotlinNativeLink>("linkDebugTest$capitalized")
    tasks.register("copyRuntimeLib_$targetName") {
        group = "onnxruntime"
        description = "Copies onnxruntime.dll next to the $targetName test binary."
        dependsOn(linkTask, extractTask)
        outputs.upToDateWhen { false }
        doLast {
            val dest = File(linkTask.get().outputFile.get().parentFile, runtimeFile)
            dest.delete()
            File(libDir, runtimeFile).copyTo(dest)
        }
    }
    tasks.configureEach {
        if (name == "${targetName}Test") {
            dependsOn("copyRuntimeLib_$targetName")
        }
    }
}

// ==================== Publishing ====================
// Signing is enabled when a signing key is provided via -Psigning.* (the
// publish workflow passes the repository secrets; local and CI mavenLocal
// tests skip signing).
val signingKeyId = providers.gradleProperty("signing.keyId").orNull

mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    if (!signingKeyId.isNullOrBlank()) {
        signAllPublications()
    }

    coordinates(
        groupId = "cn.enaium",
        artifactId = "silero-vad-kmp",
        version = "1.0.1-fixed.6.3.0"
    )

    pom {
        name = "silero-vad-kmp"
        description = "Silero VAD: pre-trained enterprise-grade Voice Activity Detector"
        url = "https://github.com/Enaium/silero-vad-kmp"
        licenses {
            license {
                name = "MIT License"
                url = "https://opensource.org/licenses/MIT"
            }
        }
        developers {
            developer {
                name = "Enaium"
                url = "https://github.com/Enaium"
            }
        }
        scm {
            connection.set("scm:git:git://github.com/Enaium/silero-vad-kmp.git")
            developerConnection.set("scm:git:ssh://github.com/Enaium/silero-vad-kmp.git")
            url.set("https://github.com/Enaium/silero-vad-kmp")
        }
    }
}
