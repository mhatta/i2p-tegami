// tegami-mail: Tegami without the router console. The engine and the web
// interface of the plugin (tegami-engine), with a web server on 127.0.0.1, as
// a program that a user starts. It needs an I2P router with I2CP, i2pd or
// Java I2P.
//
//   ./gradlew :tegami-mail:installDist
//   tegami-mail/build/install/tegami-mail/bin/tegami-mail
//   ./gradlew :tegami-mail:deb              for Debian and Ubuntu
//   ./gradlew :tegami-mail:mailPackage      with its own Java runtime, above all for Windows

import i2p.tegami.packaging.AppImage
import i2p.tegami.packaging.DebPackage

plugins {
    application
}

description = "I2P-Tegami mail client: the web interface as a program of its own"

dependencies {
    implementation(project(":tegami-engine"))
    implementation(project(":tegami-client"))

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    applicationName = "tegami-mail"
    mainClass.set("i2p.tegami.mail.MailMain")
}

val builtinNodes = rootProject.file("tegami-plugin/src/plugin/builtin-nodes.txt")
val icon = rootProject.file("tegami-engine/src/web/icon.svg")

tasks.processResources {
    into("i2p/tegami/mail") {
        from(builtinNodes)
        into("web") {
            from(rootProject.file("tegami-engine/src/web"))
        }
    }
}

distributions {
    main {
        contents {
            from(rootProject.files("LICENSE", "THIRD-PARTY.md"))
            // for the package with its own runtime
            exclude("windows/**")
            // the root build makes every archive entry 0644; scripts must run
            filesMatching("bin/*") {
                permissions { unix("0755") }
            }
        }
    }
}

tasks.withType<Test>().configureEach {
    systemProperty("i2p.dir.base", layout.buildDirectory.dir("i2p").get().asFile.absolutePath)
}

val appImage by tasks.registering(AppImage::class) {
    description = "tegami-mail with its own Java runtime, as a directory (jpackage)."
    dependsOn(tasks.installDist)
    program.set("tegami-mail")
    programDescription.set("I2P-Tegami mail")
    mainClass.set("i2p.tegami.mail.MailMain")
    appVersion.set(project.version.toString())
    libDir.set(layout.buildDirectory.dir("install/tegami-mail/lib"))
    mainJar.set(tasks.jar.flatMap { it.archiveFileName })
    destination.set(layout.buildDirectory.dir("jpackage/image"))
    workDir.set(layout.buildDirectory.dir("jpackage/work"))
}

// -> build/distributions/tegami-mail-VERSION-OS-ARCH.zip
val mailPackage by tasks.registering(Zip::class) {
    description = "tegami-mail with its own Java runtime, as a zip for this system."
    group = "distribution"
    archiveFileName.set("tegami-mail-${project.version}-${AppImage.system()}.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    into("tegami-mail") {
        from(appImage.flatMap { it.destination.dir("tegami-mail") })
        from("src/dist") {
            include("tegami-mail.conf.example")
        }
        if (AppImage.WINDOWS) {
            from("src/dist/windows")
        }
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

// Debian versions sort "~" before anything, so a snapshot comes before its release.
val debianVersion = project.version.toString().replace("-SNAPSHOT", "~snapshot") + "-1"

// A program in the user's menu, not a service: it holds that user's mail.
// -> build/distributions/tegami-mail_VERSION_all.deb
val deb by tasks.registering(DebPackage::class) {
    description = "A .deb of tegami-mail for Debian and Ubuntu (needs dpkg-deb)."
    group = "distribution"
    dependsOn(tasks.installDist)
    packageName.set("tegami-mail")
    libDir.set(layout.buildDirectory.dir("install/tegami-mail/lib"))
    debDir.set(layout.projectDirectory.dir("src/deb"))
    program(file("src/deb/tegami-mail"), "usr/bin/tegami-mail")
    put(file("src/deb/tegami-mail.desktop"), "usr/share/applications/tegami-mail.desktop")
    put(icon, "usr/share/icons/hicolor/scalable/apps/tegami-mail.svg")
    put(file("src/dist/tegami-mail.conf.example"), "usr/share/doc/tegami-mail/examples/tegami-mail.conf")
    debVersion.set(debianVersion)
    // the time of the last commit, unless given
    sourceDateEpoch.set(providers.environmentVariable("SOURCE_DATE_EPOCH").orElse(
        providers.exec {
            commandLine("git", "log", "-1", "--format=%ct")
            isIgnoreExitValue = true
        }.standardOutput.asText.map { it.trim().ifEmpty { "1767225600" } }))
    debFile.set(layout.buildDirectory.file("distributions/tegami-mail_${debianVersion}_all.deb"))
    treeDir.set(layout.buildDirectory.dir("deb/tree"))
}
