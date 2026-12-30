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

// For tools/measure/relay_sim.py: RelaySimulation is among the test sources, but is no test
tasks.register("relaySimulationClasspath") {
    description = "Compiles RelaySimulation and writes its class path to build/relaysim.classpath."
    val cp = sourceSets.test.get().runtimeClasspath
    val out = layout.buildDirectory.file("relaysim.classpath")
    dependsOn(tasks.testClasses)
    inputs.files(cp)
    outputs.file(out)
    doLast { out.get().asFile.writeText(cp.asPath) }
}
