import com.android.build.api.dsl.ApplicationExtension
import java.io.File

plugins {
    // AGP 9.x has built-in Kotlin support; applying org.jetbrains.kotlin.android
    // is an error there (Kotlin version is pinned via the root buildscript
    // classpath + gradle/libs.versions.toml, same as Dextop-rust).
    alias(libs.plugins.android.application)
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

// --- Rust core (cargo) wiring -------------------------------------------------
// The Rust crate in ../rust/redreader-core is cross-compiled for
// aarch64-linux-android and libredreader_core.so is placed in
// src/main/jniLibs/arm64-v8a/ before native-lib merging. The linker is an
// NDK clang (CI sets CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER explicitly;
// locally it is located under the SDK's ndk/ directory).

fun sdkDirPath(): String {
    System.getenv("ANDROID_HOME")?.let { return it }
    System.getenv("ANDROID_SDK_ROOT")?.let { return it }
    val localProps = rootProject.file("local.properties")
    if (localProps.exists()) {
        localProps.readLines().forEach { line ->
            if (line.startsWith("sdk.dir=")) {
                return line.removePrefix("sdk.dir=").replace("\\:", ":").trim('"')
            }
        }
    }
    throw GradleException("Android SDK not found: set ANDROID_HOME or sdk.dir in local.properties")
}

fun findNdkLinker(): String {
    System.getenv("CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER")?.let { return it }
    val ndkDir = File(sdkDirPath(), "ndk")
    val versions = ndkDir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }
        ?: throw GradleException("No NDK installed under $ndkDir")
    for (version in versions.asReversed()) {
        val clang = File(
            version,
            "toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android21-clang"
        )
        if (clang.exists()) return clang.absolutePath
    }
    throw GradleException("aarch64-linux-android21-clang not found under $ndkDir (versions: $versions)")
}

val rustTarget = "aarch64-linux-android"
val rustCrateDir = rootProject.file("rust/redreader-core")
val rustSoSource = File(rustCrateDir, "target/$rustTarget/release/libredreader_core.so")
val rustSoDest = file("src/main/jniLibs/arm64-v8a/libredreader_core.so")

val buildRustCore = tasks.register<Exec>("buildRustCore") {
    group = "build"
    description = "Cross-compile redreader-core (Rust) for $rustTarget"
    workingDir = rustCrateDir
    commandLine("cargo", "build", "--release", "--target", rustTarget)
    environment("CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER", findNdkLinker())
    inputs.dir(File(rustCrateDir, "src"))
    inputs.file(File(rustCrateDir, "Cargo.toml"))
    outputs.file(rustSoDest)
    doLast {
        check(rustSoSource.exists()) { "Cargo build did not produce ${rustSoSource.absolutePath}" }
        rustSoDest.parentFile.mkdirs()
        rustSoSource.copyTo(rustSoDest, overwrite = true)
        logger.lifecycle("Built Rust core -> ${rustSoDest.path} (${rustSoDest.length()} bytes)")
    }
}

tasks.matching {
    it.name.startsWith("merge") &&
        (it.name.contains("NativeLibs") || it.name.contains("JniLib"))
}
    .configureEach { dependsOn(buildRustCore) }

configure<ApplicationExtension> {
    namespace = "org.quantumbadger.redreader"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "org.quantumbadger.redreader"
        minSdk {
            // Material 1.14 requires API 23 (manifest merger enforces it);
            // the Java original targeted 21 with older libraries.
            version = release(23)
        }
        targetSdk {
            version = release(36)
        }
        versionCode = 183
        versionName = "1.63-rust15"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        create("testkey") {
            storeFile = rootProject.file("keystore/testkey.p12")
            storeType = "PKCS12"
            storePassword = "android"
            keyAlias = "testkey"
            keyPassword = "android"
            // minSdk 21 needs V1 for API < 24 devices; keep it enabled.
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("testkey")
            isMinifyEnabled = true
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            signingConfig = signingConfigs.getByName("testkey")
            isMinifyEnabled = false
        }
    }

    buildFeatures {
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.swiperefreshlayout)
    implementation(libs.androidx.preference)
    implementation(libs.google.material)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.dash)
    implementation(libs.androidx.media3.ui)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
