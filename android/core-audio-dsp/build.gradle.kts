import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.prayoglens.audio"
    compileSdk = 35
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.all {
            it.useJUnitPlatform()
            it.systemProperty("prayog.fixtures", rootProject.projectDir.resolve("../fixtures").canonicalPath)
            // Kotlin golden outputs that the web sandbox's Vitest parity suite checks its TS port against.
            it.systemProperty("prayog.golden", rootProject.projectDir.resolve("../web-sandbox/src/data").canonicalPath)
            // `-PwriteGolden` rewrites the golden files; without it the test asserts they are current.
            it.systemProperty("prayog.golden.write", (project.findProperty("writeGolden") != null).toString())
            it.inputs.dir(rootProject.projectDir.resolve("../fixtures"))
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(project(":core-physics"))
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
