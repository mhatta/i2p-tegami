// tegami-daemon: the headless node for built-in and other always-on nodes
// (implementation plan, M5), and the measurement tool for the I2P test
// network (implementation plan, section 6).
//
//   ./gradlew :tegami-daemon:installDist
//   tegami-daemon/build/install/tegami-node/bin/tegami-node --config tegami.conf
//   tegami-daemon/build/install/tegami-node/bin/tegami-measure pow

plugins {
    application
}

description = "I2P-Tegami headless node and measurement tool"

dependencies {
    implementation(project(":tegami-dht"))

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    applicationName = "tegami-node"
    mainClass.set("i2p.tegami.daemon.NodeMain")
}

// A second launcher for the measurement tool.
val measureScripts by tasks.registering(CreateStartScripts::class) {
    applicationName = "tegami-measure"
    mainClass.set("i2p.tegami.daemon.MeasureMain")
    outputDir = layout.buildDirectory.dir("measure-scripts").get().asFile
    classpath = tasks.startScripts.get().classpath
}

distributions {
    main {
        contents {
            // the root build makes every archive entry 0644; scripts must run
            from(measureScripts) {
                into("bin")
                filePermissions { unix("0755") }
            }
            filesMatching("bin/*") {
                permissions { unix("0755") }
            }
        }
    }
}

tasks.withType<Test>().configureEach {
    systemProperty("i2p.dir.base", layout.buildDirectory.dir("i2p").get().asFile.absolutePath)
    environment("TEGAMI_I2CP", System.getenv("TEGAMI_I2CP") ?: "")
}
