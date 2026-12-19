import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Pure Kotlin/JVM module: zero Android framework imports, testable headless in seconds.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(libs.kotlinx.serialization.json)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    // Tests read golden files from the repo-level fixtures/ directory.
    systemProperty("prayog.fixtures", rootProject.projectDir.resolve("../fixtures").canonicalPath)
    // NcertGoldenExportTest: digests of every corpus scene, read by web-sandbox/tests/ncertParity.test.ts.
    // Refresh with -PwriteGolden; without the flag the test fails when the file is stale.
    systemProperty("prayog.golden", rootProject.projectDir.resolve("../web-sandbox/src/data").canonicalPath)
    systemProperty("prayog.golden.write", (project.findProperty("writeGolden") != null).toString())
}
