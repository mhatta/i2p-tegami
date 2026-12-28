// tegami-engine: what the programs with the web interface share, the router
// plugin (tegami-plugin) and the stand-alone tegami-mail:
//
// - Engine: a TegamiClient with the JSON API of the web interface and the
//   servers for mail programs around it. It needs no router console and no
//   web server: Engine.apply takes a request and returns the answer.
// - src/web: the web interface itself, plain files. Each program packs them
//   its own way and serves them with its own headers.

description = "I2P-Tegami engine: the JSON API, mail servers and web interface"

dependencies {
    implementation(project(":tegami-client"))
    implementation(project(":tegami-mailserver"))
    // the plugin gets I2P from the router
    compileOnly(libs.i2p)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.i2p)
}

tasks.withType<Test>().configureEach {
    inputs.dir("src/web").withPathSensitivity(PathSensitivity.RELATIVE) // WebTextsTest reads it
    systemProperty("i2p.dir.base", layout.buildDirectory.dir("i2p").get().asFile.absolutePath)
    // EngineI2cpTest runs only against a router; see its comment for the variables
    for (v in listOf("TEGAMI_I2CP", "TEGAMI_I2CP_B", "TEGAMI_MAIL_KB", "TEGAMI_SEND_RATE", "TEGAMI_REPORT",
            "TEGAMI_BUDGET_S")) {
        environment(v, System.getenv(v) ?: "")
    }
    testLogging.showStandardStreams = !System.getenv("TEGAMI_I2CP").isNullOrEmpty()
}
