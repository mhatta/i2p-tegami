// tegami-plugin: the I2P router plugin (implementation plan, M6): a JSON API
// and a web interface in the router console, and a DHT node in the router.
//
//   ./gradlew :tegami-plugin:pluginZip     unsigned plugin (build/distributions)
//   ./gradlew :tegami-plugin:su3           signed plugin, see docs/milestones/m6.md
//
// The router loads webapps parent-first and its router.jar carries part of
// BouncyCastle, so the plugin is in two parts:
//
// - boot (source set "boot"): a servlet and a listener in the webapp
//   (console/webapps/tegami.war). They use only the servlet API, the JDK and
//   I2PAppContext.
// - engine (tegami-engine and what it needs): everything else, in the
//   plugin's lib/ directory, loaded by boot through a class loader that takes
//   i2p.tegami.* and org.bouncycastle.* from lib/ first. The two parts meet
//   only through JDK types (java.util.function.Function, AutoCloseable).

import org.gradle.kotlin.dsl.support.serviceOf
import org.gradle.process.ExecOperations

description = "I2P-Tegami I2P router plugin"

val boot by sourceSets.creating
val servletApi = "javax.servlet:javax.servlet-api:4.0.1"

dependencies {
    // the router provides I2P; never put it in lib/
    implementation(project(":tegami-engine"))

    "bootCompileOnly"(servletApi)
    "bootCompileOnly"(libs.i2p)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(project(":tegami-client"))
    testImplementation(libs.i2p)
    testImplementation(boot.output)
    testImplementation(servletApi)
}

// Plugin versions are compared by the router (VersionComparator); a
// -SNAPSHOT suffix is dropped. Raise tegami.version for every release.
val pluginVersion = project.version.toString().removeSuffix("-SNAPSHOT")

val webInterface = rootProject.layout.projectDirectory.dir("tegami-engine/src/web")

val war by tasks.registering(Zip::class) {
    description = "The console webapp: boot classes and the web interface."
    archiveFileName.set("tegami.war")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    from("src/boot/webapp")
    from(webInterface)
    from(boot.output) {
        into("WEB-INF/classes")
    }
}

// lib/: the engine and what it needs, without I2P (the router has it).
val pluginLib = configurations.runtimeClasspath.get()

val pluginConfig by tasks.registering {
    description = "plugin.config with the version and signer filled in."
    val out = layout.buildDirectory.file("plugin/plugin.config")
    val signer = providers.gradleProperty("tegami.signer").orElse("tegami@mail.i2p")
    // The project's own I2P site, by the hash of its key: no address book has to
    // know a name. An empty -Ptegami.updateURL= leaves the line out.
    val updateUrl = providers.gradleProperty("tegami.updateURL")
        .orElse("http://uogr2wgmxd6ds5bdbrefyrcigh2kcrg673hhrvneo472syb5gfta.b32.i2p/tegami/tegami.su3")
    val template = file("src/plugin/plugin.config")
    // locals only: the action must not refer to the script (configuration cache)
    val version = pluginVersion
    inputs.file(template)
    inputs.property("version", version)
    inputs.property("signer", signer)
    inputs.property("updateUrl", updateUrl)
    outputs.file(out)
    doLast {
        var text = template.readText(Charsets.UTF_8)
            .replace("@VERSION@", version)
            .replace("@SIGNER@", signer.get())
        text = if (updateUrl.get().isEmpty()) {
            text.lines().filterNot { it.startsWith("updateURL.su3=") }.joinToString("\n")
        } else {
            text.replace("@UPDATE_URL@", updateUrl.get())
        }
        out.get().asFile.writeText(text, Charsets.UTF_8)
    }
}

val pluginZip by tasks.registering(Zip::class) {
    description = "The unsigned plugin: the zip that the .su3 file carries."
    archiveFileName.set("tegami-plugin-$pluginVersion.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    from(pluginConfig)
    from("src/plugin") {
        exclude("plugin.config")
    }
    from(rootProject.files("LICENSE", "THIRD-PARTY.md"))
    // Without versions: an update unpacks over the old directory, and two
    // versions of a jar would both be loaded.
    into("lib") {
        // Has no classes since 0.3.0. It stays to replace the jar of 0.2.x, which held
        // the engine: nothing else would remove that.
        from(tasks.jar)
        from(pluginLib) {
            exclude("i2p-*.jar")
        }
        rename("^(.+?)-[0-9][^/]*\\.jar$", "$1.jar")
    }
    into("console/webapps") {
        from(war)
    }
}

tasks.assemble {
    dependsOn(pluginZip)
}

// Signing (docs/milestones/m6.md). The key store and its password come from
// Gradle properties or the environment, never from the repository:
//   tegami.keystore / TEGAMI_KEYSTORE, tegami.keystorePassword /
//   TEGAMI_KEYSTORE_PASSWORD, tegami.keyPassword / TEGAMI_KEY_PASSWORD.
val su3Tool by configurations.creating
dependencies {
    su3Tool(libs.i2p)
}

fun secret(prop: String, env: String) =
    providers.gradleProperty(prop).orElse(providers.environmentVariable(env))

val su3 by tasks.registering(JavaExec::class) {
    description = "Signs the plugin as a .su3 file for the router."
    group = "distribution"
    val keystore = secret("tegami.keystore", "TEGAMI_KEYSTORE")
    val storePw = secret("tegami.keystorePassword", "TEGAMI_KEYSTORE_PASSWORD")
    val keyPw = secret("tegami.keyPassword", "TEGAMI_KEY_PASSWORD")
    val signer = providers.gradleProperty("tegami.signer").orElse("tegami@mail.i2p")
    val zip = pluginZip.flatMap { it.archiveFile }
    val version = pluginVersion
    val out = layout.buildDirectory.file("distributions/tegami-$version.su3")
    inputs.file(zip)
    outputs.file(out)
    classpath = su3Tool
    mainClass.set("net.i2p.crypto.SU3File")
    // "~/" is left alone by the shell after "=", so expand it here
    val home = System.getProperty("user.home")
    val keystoreFile = keystore.map { if (it.startsWith("~/")) home + it.substring(1) else it }
    // Checked and wired up when the task runs: the passwords are never read
    // while the build is configured, and no stream is kept in the
    // configuration cache.
    doFirst {
        val missing = listOf(
            "tegami.keystore (TEGAMI_KEYSTORE)" to keystore,
            "tegami.keystorePassword (TEGAMI_KEYSTORE_PASSWORD)" to storePw,
            "tegami.keyPassword (TEGAMI_KEY_PASSWORD)" to keyPw,
        ).filter { !it.second.isPresent }.map { it.first }
        if (missing.isNotEmpty()) {
            throw GradleException("not set: " + missing.joinToString(", ") +
                ". Give them as -P properties or environment variables.")
        }
        val ks = File(keystoreFile.get())
        if (!ks.isFile) {
            throw GradleException("key store not found: $ks")
        }
        // SU3File reads the key password from standard input
        (this as JavaExec).standardInput = (keyPw.get() + "\n").byteInputStream()
    }
    argumentProviders.add(CommandLineArgumentProvider {
        listOf("sign", "-c", "PLUGIN", "-f", "ZIP", "-p", storePw.get(), zip.get().asFile.absolutePath,
            out.get().asFile.absolutePath, keystoreFile.get(), version, signer.get())
    })
    // keeps the passwords out of the configuration cache
    notCompatibleWithConfigurationCache("takes the key store passwords")
}

// Checks the signature as a router does, against the certificate it will be
// given: tegami_at_mail.i2p.crt next to the key store, or tegami.certificate.
val su3Verify by tasks.registering {
    description = "Checks the signed plugin against the signer's certificate."
    dependsOn(su3)
    val keystore = secret("tegami.keystore", "TEGAMI_KEYSTORE")
    val given = providers.gradleProperty("tegami.certificate")
    val signer = providers.gradleProperty("tegami.signer").orElse("tegami@mail.i2p")
    val plugin = layout.buildDirectory.file("distributions/tegami-$pluginVersion.su3")
    val out = layout.buildDirectory.dir("su3/certificate")
    val home = System.getProperty("user.home")
    val java = File(System.getProperty("java.home"), "bin/java").path
    val tool: FileCollection = su3Tool
    val exec = serviceOf<ExecOperations>()
    outputs.dir(out)
    outputs.upToDateWhen { false }
    doLast {
        fun file(s: String) = File(if (s.startsWith("~/")) home + s.substring(1) else s)
        val name = signer.get().replace("@", "_at_") + ".crt"
        val crt = if (given.isPresent) file(given.get()) else File(file(keystore.get()).absoluteFile.parentFile, name)
        if (!crt.isFile) {
            throw GradleException("no certificate $crt; say where it is with -Ptegami.certificate=FILE")
        }
        exec.exec {
            commandLine(java, "-cp", tool.asPath, "net.i2p.crypto.SU3File", "verifysig", "-k", crt.path,
                plugin.get().asFile.path)
        }
        val dir = out.get().asFile
        dir.deleteRecursively()
        crt.copyTo(File(dir, name)) // routers look for it under this name
    }
    notCompatibleWithConfigurationCache("follows su3, which takes the key store passwords")
}

tasks.withType<Test>().configureEach {
    systemProperty("i2p.dir.base", layout.buildDirectory.dir("i2p").get().asFile.absolutePath)
    // the class loader test loads the engine from these jars
    val zip = pluginZip.flatMap { it.archiveFile }
    inputs.file(zip)
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Dtegami.pluginZip=" + zip.get().asFile.absolutePath)
    })
}
