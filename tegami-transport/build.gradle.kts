// tegami-transport: how packets travel (spec 6.1, 6.5, 8.1).
//
// - Transport: one datagram to one I2P destination; implemented by the
//   simulated network (sim) and by I2CP with Datagram2 (i2cp).
// - Messenger: requests and responses on top of a Transport: correlation IDs,
//   the 30-second timeout, per-sender rate limits, status 8 and 9 replies.
//
// Only the i2cp package uses the I2P library.

description = "I2P-Tegami transports: I2CP/Datagram2 and a simulated network"

dependencies {
    api(project(":tegami-protocol"))
    implementation(libs.i2p)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test>().configureEach {
    // The I2CP contract tests run only when a router is given, e.g.
    //   TEGAMI_I2CP=127.0.0.1:7654 ./gradlew :tegami-transport:test
    environment("TEGAMI_I2CP", System.getenv("TEGAMI_I2CP") ?: "")
    environment("TEGAMI_I2CP_B", System.getenv("TEGAMI_I2CP_B") ?: "")
    // The I2P client library writes logs under its base directory (default: the
    // working directory); keep them in build/.
    systemProperty("i2p.dir.base", layout.buildDirectory.dir("i2p").get().asFile.absolutePath)
    // Against a router, show the tests' own output (e.g. how long the warm-up took).
    testLogging.showStandardStreams = !System.getenv("TEGAMI_I2CP").isNullOrEmpty()
}
