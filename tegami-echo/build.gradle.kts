// tegami-echo: an address that answers every signed mail by itself, so that new
// users can see that their mail goes out and that mail reaches them. For
// whoever wants to run one; it is in no package and no release.
//
//   ./gradlew :tegami-echo:installDist
//   tegami-echo/build/install/tegami-echo/bin/tegami-echo --config echo.conf

plugins {
    application
}

description = "I2P-Tegami test address: answers mail by itself"

dependencies {
    implementation(project(":tegami-client"))

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    applicationName = "tegami-echo"
    mainClass.set("i2p.tegami.echo.EchoMain")
}

distributions {
    main {
        contents {
            from(rootProject.files("LICENSE", "THIRD-PARTY.md"))
            // next to echo.conf, which names it without a directory
            from(rootProject.file("tegami-plugin/src/plugin/builtin-nodes.txt")) { into("conf") }
            filesMatching("bin/*") {
                permissions { unix("0755") }
            }
        }
    }
}
