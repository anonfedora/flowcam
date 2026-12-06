import java.io.ByteArrayOutputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Release signing: see android/keystore.properties (gitignored, not checked in).
// Generate one with:
//   keytool -genkeypair -v -keystore flowcam-release.jks -alias flowcam \
//     -keyalg RSA -keysize 4096 -validity 10950
// then write keystore.properties with storeFile/storePassword/keyAlias/keyPassword.
val keystoreProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val hasReleaseSigning = keystoreProps.getProperty("storeFile") != null

val rustDir = rootProject.file("../rust")
val jniLibsDir = layout.buildDirectory.dir("rustJniLibs")
val uniffiOutDir = layout.buildDirectory.dir("generated/uniffi")
val opusBuildDir = layout.buildDirectory.dir("opusAndroid/build")
val opusOutDir = layout.buildDirectory.dir("opusAndroid/out")
val ndkPlatform = "26"

android {
    namespace = "app.flowcam"
    compileSdk = 35
    // Pinned to 27.2.12479018 upstream; this machine only has 27.1.12297006 installed
    // (no sdkmanager available to fetch the exact pin) — functionally equivalent r27 patch.
    // Revert to "27.2.12479018" once that revision is installed via `sdkmanager --install "ndk;27.2.12479018"`.
    ndkVersion = "27.1.12297006"

    defaultConfig {
        applicationId = "app.flowcam"
        minSdk = 26          // Camera2 FULL/LEVEL_3 features, AAudio, MediaCodec async callbacks
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        // 64-bit only: smaller APK, every phone that can do 1080p60 hardware encode is arm64.
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Falls back to the debug key if keystore.properties isn't set up yet, so the
            // build still works out of the box — but that fallback must never be used for a
            // build you intend to distribute or update later; see the note above.
            signingConfig = if (hasReleaseSigning) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }

    sourceSets["main"].jniLibs.srcDir(jniLibsDir)
    sourceSets["main"].java.srcDir(uniffiOutDir)
    packaging { jniLibs { useLegacyPackaging = false } } // keep .so uncompressed + page aligned
}

// ---------------------------------------------------------------------------------------------
// Rust core: cargo-ndk builds libflowcam_android.so, uniffi-bindgen generates the Kotlin API.
//   Prereqs: rustup target add aarch64-linux-android && cargo install cargo-ndk
//            automake + libtool (for autogen.sh below): brew install automake libtool
// ---------------------------------------------------------------------------------------------

/**
 * Cross-builds libopus for Android ourselves and hands it to `audiopus_sys` via its
 * `LIBOPUS_LIB_DIR` escape hatch (see its build.rs), bypassing its normal `autogen.sh` +
 * `configure` + `make` path entirely for the Android target.
 *
 * That path is broken under cargo-ndk: audiopus_sys's build.rs shells out to `configure`
 * reading only the plain `CC`/`CXX`/`AR` env vars (not the `CC_<target>`-style ones the `cc`
 * crate and cargo-ndk cooperate on), and cargo-ndk overwrites plain `CC` with an NDK clang that
 * has no `--target` baked in, so `configure` silently falls back to building *host* objects.
 * The resulting .a was accepted by the Rust linker with only a warning ("archive member ...
 * is neither ET_REL nor LLVM bitcode") but produced a .so that dlopen-failed on-device with
 * `opus_encoder_ctl` undefined. Building it directly, with `--host=` and the NDK compiler set
 * explicitly, avoids the cargo-ndk/env interaction entirely.
 */
val buildOpusAndroid by tasks.registering {
    group = "rust"

    val hostTag = when {
        org.gradle.internal.os.OperatingSystem.current().isMacOsX -> "darwin-x86_64"
        org.gradle.internal.os.OperatingSystem.current().isLinux -> "linux-x86_64"
        else -> "windows-x86_64"
    }
    val toolchainBin = android.ndkDirectory.resolve("toolchains/llvm/prebuilt/$hostTag/bin")
    val outDir = opusOutDir.get().asFile
    val buildDir = opusBuildDir.get().asFile

    inputs.file(rustDir.resolve("Cargo.lock"))
    outputs.file(outDir.resolve("lib/libopus.a"))

    doLast {
        // audiopus_sys vendors its own copy of the libopus source; reuse that exact
        // version instead of tracking a second copy, so the phone and the OBS plugin agree.
        project.exec { workingDir = rustDir; commandLine("cargo", "fetch") }

        val cargoHome = file(System.getenv("CARGO_HOME") ?: "${System.getProperty("user.home")}/.cargo")
        val opusSrc = cargoHome.resolve("registry/src")
            .listFiles()?.flatMap { it.listFiles()?.toList().orEmpty() }
            ?.firstOrNull { it.name.startsWith("audiopus_sys-") }
            ?.resolve("opus")
            ?.takeIf { it.exists() }
            ?: throw GradleException(
                "audiopus_sys source not found under $cargoHome/registry/src " +
                    "(ran `cargo fetch` in $rustDir but it's still missing).",
            )

        buildDir.deleteRecursively()
        buildDir.mkdirs()
        project.copy { from(opusSrc); into(buildDir) }

        // Extra aclocal search paths: Homebrew's libtool keg isn't always linked into the
        // default aclocal dirlist, which otherwise fails autogen.sh with "AM_PROG_LIBTOOL:
        // undefined or overquoted macro".
        val extraAclocal = listOf(file("/opt/homebrew/Cellar/libtool"), file("/usr/local/Cellar/libtool"))
            .flatMap { it.listFiles()?.toList().orEmpty() }
            .map { it.resolve("share/aclocal") }
            .filter { it.exists() }
            .joinToString(":") { it.absolutePath }
        val aclocalEnv = mapOf(
            "ACLOCAL_PATH" to listOfNotNull(extraAclocal.ifBlank { null }, System.getenv("ACLOCAL_PATH"))
                .joinToString(":"),
        )
        project.exec { workingDir = buildDir; environment(aclocalEnv); commandLine("sh", "autogen.sh") }

        val toolchainEnv = mapOf(
            "CC" to toolchainBin.resolve("aarch64-linux-android$ndkPlatform-clang").absolutePath,
            "CXX" to toolchainBin.resolve("aarch64-linux-android$ndkPlatform-clang++").absolutePath,
            "AR" to toolchainBin.resolve("llvm-ar").absolutePath,
            "RANLIB" to toolchainBin.resolve("llvm-ranlib").absolutePath,
        )
        project.exec {
            workingDir = buildDir
            environment(toolchainEnv)
            commandLine(
                "sh", "configure",
                "--host=aarch64-linux-android",
                "--enable-static", "--disable-shared",
                "--disable-doc", "--disable-extra-programs", "--with-pic",
                "--prefix=${outDir.absolutePath}",
            )
        }
        val jobs = Runtime.getRuntime().availableProcessors().toString()
        project.exec { workingDir = buildDir; environment(toolchainEnv); commandLine("make", "-j", jobs) }
        project.exec { workingDir = buildDir; environment(toolchainEnv); commandLine("make", "install") }
    }
}

val cargoBuild by tasks.registering(Exec::class) {
    group = "rust"
    dependsOn(buildOpusAndroid)
    workingDir = rustDir
    environment("ANDROID_NDK_HOME", android.ndkDirectory.absolutePath)
    environment("LIBOPUS_LIB_DIR", opusOutDir.get().asFile.resolve("lib").absolutePath)
    commandLine(
        "cargo", "ndk",
        "-t", "arm64-v8a",
        "--platform", ndkPlatform,
        "-o", jniLibsDir.get().asFile.absolutePath,
        "build", "--release", "-p", "flowcam-android",
    )
    inputs.dir(rustDir.resolve("crates"))
    inputs.file(opusOutDir.get().asFile.resolve("lib/libopus.a"))
    outputs.dir(jniLibsDir)
}

val uniffiBindgen by tasks.registering(Exec::class) {
    group = "rust"
    dependsOn(cargoBuild)
    workingDir = rustDir
    val lib = jniLibsDir.get().file("arm64-v8a/libflowcam_android.so").asFile
    commandLine(
        "cargo", "run", "--release", "--bin", "uniffi-bindgen", "--",
        "generate", "--library", lib.absolutePath,
        "--language", "kotlin",
        "--config", rustDir.resolve("crates/flowcam-android/uniffi.toml").absolutePath,
        "--out-dir", uniffiOutDir.get().asFile.absolutePath,
        "--no-format",
    )
    outputs.dir(uniffiOutDir)
}

tasks.named("preBuild") { dependsOn(uniffiBindgen) }

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.fragment.ktx)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation("${libs.jna.get()}@aar")
    implementation(libs.play.services.code.scanner)
}
