// tegami-daemon: the headless node for built-in and other always-on nodes
// (implementation plan, M5).
//
//   ./gradlew :tegami-daemon:installDist
//   tegami-daemon/build/install/tegami-node/bin/tegami-node --config tegami.conf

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

distributions {
    main {
        contents {
            // the root build makes every archive entry 0644; scripts must run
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
