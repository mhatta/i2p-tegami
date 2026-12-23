// tegami-client: what every Tegami application does with the mail layer,
// whatever its screens are made of: the plugin's web interface calls it
// through its JSON API, the Android app directly.
//
// - TegamiClient: connects to the router and runs the DHT node; the local
//   store with its password, automatic lock and settings; identities,
//   contacts, received mail, sending and trying again, delivery.
// - Mime, Json: composing and reading mail; the documents in the store.
//
// No HTTP, no server and no screen here: those belong to the applications.

description = "I2P-Tegami client: the part the applications share"

dependencies {
    api(project(":tegami-core"))

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test>().configureEach {
    systemProperty("i2p.dir.base", layout.buildDirectory.dir("i2p").get().asFile.absolutePath)
}
