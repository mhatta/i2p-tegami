// tegami-core: the mail layer (spec 4, 7.2, 7.6, 9, 10).
//
// - Identity, Contact: signing keys, encryption keys and their rotation,
//   key bundles, private mailbox secrets.
// - LocalStore, MailState: everything kept on the device, encrypted with
//   keys derived from the master key.
// - HeaderFilter, MessageCodec: headers allowed on the wire, fragments,
//   compression and padding.
// - MailClient: send, receive, delete and maintenance on top of tegami-dht.

description = "I2P-Tegami mail layer: identities, sending, receiving, local storage"

dependencies {
    api(project(":tegami-dht"))

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

// SpecParametersTest compares the constants with the specification
tasks.test {
    inputs.file(rootProject.file("docs/spec/09-parameters.md")).withPathSensitivity(PathSensitivity.RELATIVE)
}
