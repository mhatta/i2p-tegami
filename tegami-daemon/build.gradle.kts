// tegami-daemon: the headless node for built-in and other always-on nodes
// (implementation plan, M5), and the measurement tool for the I2P test
// network (implementation plan, section 6).
//
//   ./gradlew :tegami-daemon:installDist
//   tegami-daemon/build/install/tegami-node/bin/tegami-node --config tegami.conf
//   tegami-daemon/build/install/tegami-node/bin/tegami-measure pow
//   ./gradlew :tegami-daemon:nodePackage    with its own Java runtime, below
//   ./gradlew :tegami-daemon:deb            a .deb for Debian and Ubuntu, below

import i2p.tegami.packaging.AppImage
import i2p.tegami.packaging.DebPackage

plugins {
    application
}

description = "I2P-Tegami headless node and measurement tool"

dependencies {
    implementation(project(":tegami-dht"))
    implementation(project(":tegami-core")) // tegami-measure mail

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

// The built-in nodes: one list for every package, the plugin's.
val builtinNodes = rootProject.file("tegami-plugin/src/plugin/builtin-nodes.txt")

distributions {
    main {
        contents {
            from(rootProject.files("LICENSE", "THIRD-PARTY.md"))
            // next to tegami.conf, which names it without a directory
            from(builtinNodes) { into("conf") }
            // the root build makes every archive entry 0644; scripts must run
            from(measureScripts) {
                into("bin")
                filePermissions { unix("0755") }
            }
            // the service wrapper files are for the package with its own runtime
            exclude("windows/**")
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

// A node with its own Java runtime (jpackage), for machines without Java,
// above all Windows. jpackage makes an image for the system it runs on, so
// the Windows package is built on Windows (the "windows" job in CI):
//
//   ./gradlew :tegami-daemon:nodePackage
//   -> build/distributions/tegami-node-VERSION-OS-ARCH.zip
//
// Not part of assemble: jpackage is slow and its output is not reproducible.

val appImage by tasks.registering(AppImage::class) {
    description = "The node with its own Java runtime, as a directory (jpackage)."
    dependsOn(tasks.installDist)
    program.set("tegami-node")
    programDescription.set("I2P-Tegami headless node")
    mainClass.set("i2p.tegami.daemon.NodeMain")
    launchers.put("tegami-measure", "i2p.tegami.daemon.MeasureMain")
    javaOptions.add("-Xmx256m")
    appVersion.set(project.version.toString())
    libDir.set(layout.buildDirectory.dir("install/tegami-node/lib"))
    mainJar.set(tasks.jar.flatMap { it.archiveFileName })
    destination.set(layout.buildDirectory.dir("jpackage/image"))
    workDir.set(layout.buildDirectory.dir("jpackage/work"))
}

val nodePackage by tasks.registering(Zip::class) {
    description = "The node with its own Java runtime, as a zip for this system."
    group = "distribution"
    archiveFileName.set("tegami-node-${project.version}-${AppImage.system()}.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    into("tegami-node") {
        from(appImage.flatMap { it.destination.dir("tegami-node") })
        from("src/dist") {
            include("conf/**")
            if (AppImage.WINDOWS) include("windows/**") else include("systemd/**")
        }
        from(builtinNodes) { into("conf") }
        from(rootProject.files("LICENSE", "THIRD-PARTY.md"))
        // launchers and the runtime's programs must stay executable
        eachFile {
            if (relativePath.segments.size >= 2 && relativePath.segments[relativePath.segments.size - 2] == "bin" ||
                    name == "jspawnhelper" || name.endsWith(".so")) {
                permissions { unix("0755") }
            }
        }
    }
}

// A .deb for Debian and Ubuntu (docs/milestones/m5.md): the node's jars and
// the two libraries it uses (I2P core, Bouncy Castle) in
// /usr/share/tegami-node/lib, Java from the system, a systemd service run as
// the user tegami. Not a package for the Debian archive, which would depend
// on Debian's libraries instead of carrying them. Needs dpkg-deb, so it is
// not part of assemble; CI builds it and runs lintian.
//
//   ./gradlew :tegami-daemon:deb
//   -> build/distributions/tegami-node_VERSION_all.deb

// Debian versions sort "~" before anything, so a snapshot comes before its release.
val debianVersion = project.version.toString().replace("-SNAPSHOT", "~snapshot") + "-1"

val deb by tasks.registering(DebPackage::class) {
    description = "A .deb of the node for Debian and Ubuntu (needs dpkg-deb)."
    group = "distribution"
    dependsOn(tasks.installDist)
    packageName.set("tegami-node")
    libDir.set(layout.buildDirectory.dir("install/tegami-node/lib"))
    debDir.set(layout.projectDirectory.dir("src/deb"))
    program(file("src/deb/tegami-node"), "usr/bin/tegami-node")
    program(file("src/deb/tegami-measure"), "usr/bin/tegami-measure")
    put(file("src/deb/tegami.conf"), "etc/tegami/tegami.conf")
    put(file("src/deb/tegami-node.service"), "usr/lib/systemd/system/tegami-node.service")
    put(builtinNodes, "usr/share/tegami-node/builtin-nodes.txt")
    debVersion.set(debianVersion)
    // the time of the last commit, unless given
    sourceDateEpoch.set(providers.environmentVariable("SOURCE_DATE_EPOCH").orElse(
        providers.exec {
            commandLine("git", "log", "-1", "--format=%ct")
            isIgnoreExitValue = true
        }.standardOutput.asText.map { it.trim().ifEmpty { "1767225600" } }))
    debFile.set(layout.buildDirectory.file("distributions/tegami-node_${debianVersion}_all.deb"))
    treeDir.set(layout.buildDirectory.dir("deb/tree"))
}
