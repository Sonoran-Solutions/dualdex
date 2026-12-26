import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Play-clean standalone companion. It must never gain a permission, an emulator
// core or a dependency on :app; tools/ci/check_champions_play_clean.py enforces that.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing: same external credentials and fail-closed policy as :app
// (see app/build.gradle.kts and RELEASE_ENGINEERING.md).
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

// Opt-in release R8 dry run: -Pdualdex.enableMinify=true. Default stays off
// until a signed release is verified on hardware.
val enableMinify: Boolean =
    (project.findProperty("dualdex.enableMinify") as String?)?.toBoolean() ?: false

android {
    namespace = "com.dualdex.champions.app"
    compileSdk = 36
    // Selects the strip tool for libdualdex_calc.so; this module builds no native code itself.
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.dualdex.champions"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-dev"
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
            // JNI keep rules come from :core-calc's consumer-rules.pro.
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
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

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            useLegacyPackaging = false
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

// Framework widgets only. androidx.core would add a permission to the merged manifest.
dependencies {
    implementation(project(":core-domain"))
    implementation(project(":core-calc"))

    testImplementation("junit:junit:4.13.2")
}
