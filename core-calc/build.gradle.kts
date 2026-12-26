import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// The engine bundle has one committed copy, owned by :app until DamageCalculator
// moves into this module (docs/PACKAGING_SPLIT_PREP.md step 4).
val calcBundle = rootProject.file("app/src/main/assets/calc_bundle.js")

// Not a Copy task: Copy reports NO-SOURCE and succeeds when its input is missing,
// while a missing inputs.file fails the build.
val copyCalcBundle = tasks.register("copyCalcBundle") {
    val source = calcBundle
    val target = layout.buildDirectory.file("generated/calcAssets/calc_bundle.js")
    inputs.file(source).withPropertyName("calcBundle").withPathSensitivity(PathSensitivity.NONE)
    outputs.file(target)
    doLast {
        source.copyTo(target.get().asFile, overwrite = true)
    }
}

android {
    namespace = "com.dualdex.core.calc"
    compileSdk = 36
    ndkVersion = "27.2.12479018"

    defaultConfig {
        minSdk = 28
        consumerProguardFiles("consumer-rules.pro")

        ndk {
            abiFilters.addAll(listOf("arm64-v8a", "x86_64"))
        }

        externalNativeBuild {
            cmake {
                cFlags("-std=c11", "-Wall", "-Wextra")
                // C only: no C++ runtime is linked or packaged.
                arguments("-DANDROID_STL=none")
                // NDK r27 aligns segments to 4 KB unless asked for 16 KB page support.
                arguments("-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/calcAssets"))

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

tasks.named("preBuild") {
    dependsOn(copyCalcBundle)
}

// ShippedBundleContractTest evaluates the shipped bundle through this script.
tasks.withType<Test>().configureEach {
    inputs.files(calcBundle, rootProject.file("tools/calc-bundler/run_production_request.js"))
        .withPropertyName("calcBundleRuntime")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

dependencies {
    api(project(":core-domain"))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
