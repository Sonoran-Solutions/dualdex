// Pure JVM domain code shared by :app and :app-champions. No Android plugin and
// no Android dependency, so android.* cannot compile here;
// tools/ci/check_core_domain_pure.py also guards the sources.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}

dependencies {
    // The Android framework provides org.json at runtime, so it is never packaged.
    // Use only the API subset that android.jar also declares.
    compileOnly("org.json:json:20240303")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
