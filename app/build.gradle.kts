import java.util.Properties
import java.util.concurrent.TimeUnit
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// ---------------------------------------------------------------------------
// Release signing (issue #38).
//
// Production signing secrets MUST live outside this repository. They are read
// from environment variables (DUALDEX_*) or, optionally, a gitignored local
// `signing.properties` file at the repository root. No secret value is ever
// embedded in Gradle source and no keystore is committed.
//
// The release build type is fail-closed: if the required credentials are
// missing, the release build fails with a clear, understandable error instead
// of silently producing an unsigned or debug-signed APK. Debug builds and
// canonical CI (`./ci.sh test|build|all`) never require these credentials.
// ---------------------------------------------------------------------------

val signingProperties = Properties().apply {
    val file = rootProject.file("signing.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

// Environment variables take precedence over signing.properties.
fun releaseSecret(name: String): String? =
    System.getenv(name)?.takeIf { it.isNotBlank() }
        ?: signingProperties.getProperty(name)?.takeIf { it.isNotBlank() }

val releaseSigningConfigured: Boolean =
    listOf(
        "DUALDEX_KEYSTORE_PATH",
        "DUALDEX_KEYSTORE_PASSWORD",
        "DUALDEX_KEY_ALIAS",
        "DUALDEX_KEY_PASSWORD",
    ).all { releaseSecret(it) != null }

val RELEASE_SIGNING_ERROR: String =
    "Production signing credentials are not configured.\n" +
        "Set DUALDEX_KEYSTORE_PATH, DUALDEX_KEYSTORE_PASSWORD,\n" +
        "DUALDEX_KEY_ALIAS, and DUALDEX_KEY_PASSWORD.\n" +
        "See RELEASE_ENGINEERING.md for the release-signing workflow."

// ---------------------------------------------------------------------------
// Build commit identity for diagnostics.
//
// GIT_COMMIT_SHA is the first 12 characters of `git rev-parse HEAD`, lowercase
// hex, or the literal "unknown" when git/.git is unavailable (e.g. a source
// tarball) or returns anything else. Resolution never fails the build.
// ---------------------------------------------------------------------------
val gitCommitSha: String = try {
    val process = ProcessBuilder("git", "rev-parse", "HEAD")
        .directory(rootProject.projectDir)
        .redirectErrorStream(false)
        .start()
    process.outputStream.close()
    val finished = process.waitFor(10L, TimeUnit.SECONDS)
    if (!finished) {
        process.destroyForcibly()
        "unknown"
    } else {
        val out = process.inputStream.bufferedReader().readText().trim().lowercase()
        if (process.exitValue() == 0 && Regex("^[0-9a-f]{40}([0-9a-f]{24})?$").matches(out)) {
            out.take(12)
        } else {
            "unknown"
        }
    }
} catch (e: Exception) {
    "unknown"
}

// Opt-in release R8 dry run: -Pdualdex.enableMinify=true. Default stays off
// until a signed release is verified on hardware.
val enableMinify: Boolean =
    (project.findProperty("dualdex.enableMinify") as String?)?.toBoolean() ?: false

android {
    namespace = "com.dualdex"
    compileSdk = 36
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.dualdex"
        minSdk = 28
        targetSdk = 36

        // Monotonic versionCode policy (see RELEASE_ENGINEERING.md):
        // every distributed Android build increments versionCode by 1 and it
        // must never decrease or be reused. versionName carries the human
        // semantic version.
        //
        // DualDex is still pre-beta: 0.9.0-dev is the current development
        // identity. The planned first public beta is 0.9.0-beta.1, set at the
        // actual release cut. versionCode stays 1 until a build is distributed.
        versionCode = 1
        versionName = "0.9.0-dev"

        buildConfigField("String", "GIT_COMMIT_SHA", "\"$gitCommitSha\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters.addAll(listOf("arm64-v8a", "x86_64"))
        }

        externalNativeBuild {
            cmake {
                cFlags("-std=c11", "-Wall", "-Wextra")
                arguments("-DANDROID_STL=c++_shared")
            }
        }
    }

    buildFeatures {
        // Generate BuildConfig so About/diagnostics can read VERSION_NAME,
        // VERSION_CODE, BUILD_TYPE, and APPLICATION_ID from Android-generated
        // build metadata instead of a duplicated hand-maintained string.
        buildConfig = true
    }

    signingConfigs {
        // The production release signing config. Only created when real
        // external credentials are available; otherwise release stays unsigned
        // and the validateReleaseSigning task fails the build first.
        if (releaseSigningConfigured) {
            create("release") {
                storeFile = file(releaseSecret("DUALDEX_KEYSTORE_PATH")!!)
                storePassword = releaseSecret("DUALDEX_KEYSTORE_PASSWORD")
                keyAlias = releaseSecret("DUALDEX_KEY_ALIAS")
                keyPassword = releaseSecret("DUALDEX_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = enableMinify
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Never fall back to debug signing for a release build.
            if (releaseSigningConfigured) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            isDebuggable = true
            isJniDebuggable = true
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true

        // The Heart & Soul source-validation tests are opt-in so the canonical
        // `./ci.sh test` gate stays self-contained: no ROM, no network, and no
        // external checkout. `./ci.sh source-check` sets -Pdualdex.hns.upstreamCheck=true
        // and points HNS_UPSTREAM_DIR at a pinned checkout.
        //
        // `dualdex.census.generate` REGENERATES the committed issue #84 census artifacts
        // instead of comparing against them. No gate sets it: `./ci.sh test` and
        // `./ci.sh source-check` both run the census and fail when the committed
        // artifacts are stale.
        unitTests.all {
            it.maxHeapSize = "1536m"
            val upstreamCheck =
                (project.findProperty("dualdex.hns.upstreamCheck") as String?) ?: "false"
            it.systemProperty("dualdex.hns.upstreamCheck", upstreamCheck)
            val censusGenerate =
                (project.findProperty("dualdex.census.generate") as String?) ?: "false"
            it.systemProperty("dualdex.census.generate", censusGenerate)
            val censusFull =
                (project.findProperty("dualdex.census.full") as String?) ?: "false"
            it.systemProperty("dualdex.census.full", censusFull)
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            // CoreLocator dlopen()s the bundled core by path, so libraries must be extracted to
            // nativeLibraryDir. Extraction also makes APK zip alignment irrelevant, but not ELF
            // segment alignment: see "16 KB page sizes" in RELEASE_ENGINEERING.md.
            useLegacyPackaging = true
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// Fail-closed gate for production releases. Wired to `preReleaseBuild`, the
// lifecycle task that every release-variant task depends on, so an intended
// public release fails fast (before any native build) with a clear message
// when credentials are absent instead of silently producing an unsigned or
// debug-signed APK.
val validateReleaseSigning = tasks.register("validateReleaseSigning") {
    group = "verification"
    description = "Fails unless production release-signing credentials are configured."
    doLast {
        if (!releaseSigningConfigured) {
            throw GradleException(RELEASE_SIGNING_ERROR)
        }
        val keystorePath = releaseSecret("DUALDEX_KEYSTORE_PATH")!!
        if (!file(keystorePath).exists()) {
            throw GradleException("Configured DualDex production keystore does not exist: $keystorePath")
        }
    }
}

tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    dependsOn(validateReleaseSigning)
}

dependencies {
    implementation(project(":core-domain"))

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.documentfile:documentfile:1.0.0")
    implementation("androidx.window:window:1.5.1")
    implementation("com.google.android.material:material:1.12.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
