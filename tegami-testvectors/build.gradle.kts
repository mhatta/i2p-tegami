// tegami-testvectors: generates the test vectors published as Appendix C of the
// protocol specification. Run with
//
//     ./gradlew :tegami-testvectors:run --args="docs/test-vectors"
//
// The generated files are committed; the test task regenerates them in memory
// and fails if they differ, so any change to the wire-level crypto is caught.

plugins {
    application
}

description = "I2P-Tegami test vector generator (spec Appendix C)"

dependencies {
    implementation(project(":tegami-protocol"))

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass.set("i2p.tegami.testvectors.Generator")
}

tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
}

tasks.withType<Test>().configureEach {
    systemProperty("tegami.vectorsDir", rootProject.file("docs/test-vectors").absolutePath)
}
