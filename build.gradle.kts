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
    alias(libs.plugins.kembeddable)
}

group = "cn.enaium"
version = "1.0.0"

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
            }
        }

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

// ==================== kembeddable ====================
kembeddable {
    resourcePath.apply {
        add(File("src/commonMain/resource"))
    }
    compression = true
    // Chunks must stay under 48 KB of base64 (65535 bytes) so the generated
    // string constants fit into Android DEX files.
    maxSingleFileSize = 32
    packageName = "cn.enaium.silero.vad.model"
}

// The generated resource index (base64-sliced model bytes) lives in
// commonMain, so make sure it is produced before any compilation.
tasks.matching { it.name.startsWith("compile") }.configureEach {
    dependsOn("generateResources")
}

// ==================== Native: ship libonnxruntime next to binaries ====================
// The klib embeds an @loader_path / $ORIGIN rpath pointing next to the
// produced binary, so the matching prebuilt libonnxruntime shared library has
// to be copied beside it at build time.
val nativeRuntimeLib = mapOf(
    "macosArm64" to libs.onnxruntime.lib.macosarm64,
    "macosX64" to libs.onnxruntime.lib.macosx64,
    "linuxX64" to libs.onnxruntime.lib.linuxx64,
    "mingwX64" to libs.onnxruntime.lib.mingwx64,
)

kotlin.targets.withType<KotlinNativeTarget>().configureEach {
    val targetName = name
    val runtimeFile = when (targetName) {
        "macosArm64" -> "libonnxruntime.1.dylib"
        "macosX64" -> "libonnxruntime.1.23.2.dylib"
        "linuxX64" -> "libonnxruntime.so.1"
        "mingwX64" -> "onnxruntime.dll"
        else -> null
    }
    if (runtimeFile != null) {
        val libDir = layout.buildDirectory.dir("onnxruntime-lib-$targetName").get().asFile
        val extractTask = tasks.register("extractRuntimeLib_$targetName") {
            group = "onnxruntime"
            description = "Extracts the $targetName libonnxruntime from the published artifact."
            outputs.dir(libDir)
            doLast {
                libDir.mkdirs()
                val libJar = configurations.detachedConfiguration(
                    dependencies.create(nativeRuntimeLib.getValue(targetName).get().toString())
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
                // The linker looks for the unversioned name
                // (libonnxruntime.dylib / libonnxruntime.so), which the
                // published jars only carry as versioned/SONAME files.
                val linkerName = when (targetName) {
                    "macosArm64", "macosX64" -> "libonnxruntime.dylib"
                    "linuxX64" -> "libonnxruntime.so"
                    "mingwX64" -> "onnxruntime.dll"
                    else -> null
                }
                if (linkerName != null && linkerName != runtimeFile) {
                    File(libDir, runtimeFile).copyTo(File(libDir, linkerName), overwrite = true)
                }
            }
        }

        // The onnxruntime-kmp klib embeds the publisher's (nonexistent on
        // consumer machines) link path, so point the linker at our extracted
        // copy explicitly.
        binaries.withType<NativeBinary>().configureEach {
            linkerOpts("-L${libDir.absolutePath}", "-lonnxruntime")
            linkTaskProvider.get().dependsOn(extractTask)
        }

        // Copy the shared library next to the test binary, where the klib's
        // embedded @loader_path / $ORIGIN rpath finds it at run time.
        val capitalized = targetName.replaceFirstChar { it.uppercase() }
        val linkTask = tasks.named<KotlinNativeLink>("linkDebugTest$capitalized")
        tasks.register("copyRuntimeLib_$targetName") {
            group = "onnxruntime"
            description = "Copies libonnxruntime next to the $targetName test binary."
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
        version = "1.0.0"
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
