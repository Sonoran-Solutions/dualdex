plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// The engine bundle has one committed copy, owned by :app until DamageCalculator
// moves into this module (docs/PACKAGING_SPLIT_PREP.md step 4).
val copyCalcBundle = tasks.register<Copy>("copyCalcBundle") {
    val bundle = rootProject.layout.projectDirectory.file("app/src/main/assets/calc_bundle.js")
    from(bundle)
    into(layout.buildDirectory.dir("generated/calcAssets"))
    doFirst {
        if (!bundle.asFile.isFile) throw GradleException("Missing calculator bundle: ${bundle.asFile}")
    }
}

android {
    namespace = "com.dualdex.core.calc"
    compileSdk = 34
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

    kotlinOptions {
        jvmTarget = "17"
    }
}

tasks.named("preBuild") {
    dependsOn(copyCalcBundle)
}

dependencies {
    api(project(":core-domain"))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
