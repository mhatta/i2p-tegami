// tegami-protocol: wire formats of the data packets (spec section 7, key bundle
// 4.3, node record 6.2) and the communication packets (section 8), with the
// validation rules that receivers MUST apply. Pure Java; no I2P dependency.

description = "I2P-Tegami packet formats"

dependencies {
    api(project(":tegami-crypto"))

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

// Writes the test runtime classpath for tools/fuzz/run-jazzer.sh.
val testRuntimeClasspath = the<SourceSetContainer>()["test"].runtimeClasspath

val fuzzClasspath by tasks.registering {
    description = "Writes the classpath of the fuzz targets to build/fuzz-classpath.txt"
    val classpath = testRuntimeClasspath
    val output = layout.buildDirectory.file("fuzz-classpath.txt")
    dependsOn("testClasses")
    inputs.files(classpath)
    outputs.file(output)
    doLast {
        output.get().asFile.writeText(classpath.asPath)
    }
}
