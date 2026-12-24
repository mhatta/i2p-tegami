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
// - engine (source set "main"): everything else, in the plugin's lib/
//   directory, loaded by boot through a class loader that takes
//   i2p.tegami.* and org.bouncycastle.* from lib/ first. The two parts meet
//   only through JDK types (java.util.function.Function, AutoCloseable).

description = "I2P-Tegami I2P router plugin"

val boot by sourceSets.creating
val servletApi = "javax.servlet:javax.servlet-api:4.0.1"

dependencies {
    implementation(project(":tegami-client"))
    implementation(project(":tegami-mailserver"))
    // the router provides I2P; never put it in lib/
    compileOnly(libs.i2p)

    "bootCompileOnly"(servletApi)
    "bootCompileOnly"(libs.i2p)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.i2p)
    testImplementation(boot.output)
    testImplementation(servletApi)
}

// Plugin versions are compared by the router (VersionComparator); a
// -SNAPSHOT suffix is dropped. Raise tegami.version for every release.
val pluginVersion = project.version.toString().removeSuffix("-SNAPSHOT")

val war by tasks.registering(Zip::class) {
    description = "The console webapp: boot classes and the web interface."
    archiveFileName.set("tegami.war")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    from("src/boot/webapp")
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

tasks.withType<Test>().configureEach {
    systemProperty("i2p.dir.base", layout.buildDirectory.dir("i2p").get().asFile.absolutePath)
    // EngineI2cpTest runs only against a router; see its comment for the variables
    for (v in listOf("TEGAMI_I2CP", "TEGAMI_I2CP_B", "TEGAMI_MAIL_KB", "TEGAMI_SEND_RATE", "TEGAMI_REPORT",
            "TEGAMI_BUDGET_S")) {
        environment(v, System.getenv(v) ?: "")
    }
    testLogging.showStandardStreams = !System.getenv("TEGAMI_I2CP").isNullOrEmpty()
    // the class loader test loads the engine from these jars
    val zip = pluginZip.flatMap { it.archiveFile }
    inputs.file(zip)
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Dtegami.pluginZip=" + zip.get().asFile.absolutePath)
    })
}
