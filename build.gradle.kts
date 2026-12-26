// I2P-Tegami root build.
//
// Every module targets Java 17 bytecode (`--release 17`) so that it runs on the
// JVM that current I2P requires and on Android. Builds are expected to use JDK 21.
// What the Android app uses (crypto, protocol, transport, dht, core, client) keeps
// to the classes of Android 8.0 (API 26), besides what D8 adds: records, List.of
// and the like, String.strip and isBlank.
//
// Archives are made reproducible: no file timestamps, a fixed entry order and
// fixed permissions, so that two builds of the same commit produce identical
// jars (checked in CI). This is a prerequisite for F-Droid.

import i2p.tegami.packaging.AndroidApk
import i2p.tegami.packaging.ReleaseCheck
import i2p.tegami.packaging.WindowsPackages
import java.security.MessageDigest

subprojects {
    apply(plugin = "java-library")

    group = "net.i2p.tegami"
    version = rootProject.property("tegami.version") as String

    extensions.configure<JavaPluginExtension> {
        withSourcesJar()
    }

    tasks.withType<JavaCompile>().configureEach {
        options.release.set(17)
        options.encoding = "UTF-8"
        options.compilerArgs.addAll(listOf("-Xlint:all", "-Xlint:-serial", "-Werror"))
    }

    tasks.withType<Javadoc>().configureEach {
        options.encoding = "UTF-8"
        (options as StandardJavadocDocletOptions).addBooleanOption("Xdoclint:none", true)
    }

    tasks.withType<AbstractArchiveTask>().configureEach {
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
        filePermissions { unix("0644") }
        dirPermissions { unix("0755") }
    }

    tasks.withType<Jar>().configureEach {
        manifest {
            attributes(
                "Implementation-Title" to project.name,
                "Implementation-Version" to project.version,
            )
        }
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        testLogging {
            events("failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
}

// Everything a release on GitHub holds, in release/VERSION/ (docs/releases/README.md):
//
//   ./gradlew release
//
// -Ptegami.release.without=android,windows   leaves parts out: plugin, deb, android, windows
// -Ptegami.release.trial=true                of any commit, to try it

val releaseVersion = property("tegami.version") as String
val without = providers.gradleProperty("tegami.release.without").getOrElse("")
    .split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
val parts = setOf("plugin", "deb", "android", "windows")
check(parts.containsAll(without)) { "tegami.release.without takes $parts, not ${without - parts}" }

fun secret(prop: String, env: String) = providers.gradleProperty(prop).orElse(providers.environmentVariable(env))

val releaseCheck by tasks.registering(ReleaseCheck::class) {
    description = "Whether this commit can be released under its version."
    version.set(releaseVersion)
    trial.set(providers.gradleProperty("tegami.release.trial").map { it.toBoolean() }.orElse(false))
    repository.set(layout.projectDirectory)
    notes.add("docs/releases/$releaseVersion.md")
    // asked for now, not after minutes of building
    fun needs(prop: String, env: String) {
        if (!secret(prop, env).isPresent) {
            missing.add("$prop ($env)")
        }
    }
    if ("plugin" !in without) {
        needs("tegami.keystore", "TEGAMI_KEYSTORE")
        needs("tegami.keystorePassword", "TEGAMI_KEYSTORE_PASSWORD")
        needs("tegami.keyPassword", "TEGAMI_KEY_PASSWORD")
    }
    if ("android" !in without) {
        needs("tegami.android.keystore", "TEGAMI_ANDROID_KEYSTORE")
        needs("tegami.android.keystorePassword", "TEGAMI_ANDROID_KEYSTORE_PASSWORD")
        val code = rootProject.property("tegami.versionCode")
        notes.add("fastlane/metadata/android/en-US/changelogs/$code.txt")
        notes.add("fastlane/metadata/android/ja-JP/changelogs/$code.txt")
    }
}

val releaseApk by tasks.registering(AndroidApk::class) {
    description = "The Android app, signed (needs the Android SDK)."
    mustRunAfter(releaseCheck)
    version.set(releaseVersion)
    repository.set(layout.projectDirectory)
    gradle.set(project.gradle.gradleHomeDir!!.absolutePath)
    keystore.set(secret("tegami.android.keystore", "TEGAMI_ANDROID_KEYSTORE"))
    keystorePassword.set(secret("tegami.android.keystorePassword", "TEGAMI_ANDROID_KEYSTORE_PASSWORD"))
    keyPassword.set(secret("tegami.android.keyPassword", "TEGAMI_ANDROID_KEY_PASSWORD"))
    destination.set(layout.buildDirectory.dir("release/android"))
    outputs.upToDateWhen { false }
    notCompatibleWithConfigurationCache("takes the key store passwords")
}

val releaseWindows by tasks.registering(WindowsPackages::class) {
    description = "The packages for Windows that CI made of this commit (needs gh)."
    mustRunAfter(releaseCheck)
    programs.set(listOf("tegami-node", "tegami-mail"))
    version.set(releaseVersion)
    repository.set(layout.projectDirectory)
    destination.set(layout.buildDirectory.dir("release/windows"))
    outputs.upToDateWhen { false }
}

subprojects {
    tasks.configureEach {
        mustRunAfter(releaseCheck)
    }
}

val release by tasks.registering(Sync::class) {
    description = "Builds, signs and collects the files of a release in release/VERSION/."
    group = "distribution"
    dependsOn(releaseCheck)
    into(layout.projectDirectory.dir("release/$releaseVersion"))
    if ("plugin" !in without) {
        dependsOn(":tegami-plugin:su3Verify")
        from("tegami-plugin/build/distributions/tegami-${releaseVersion.removeSuffix("-SNAPSHOT")}.su3")
        from("tegami-plugin/build/su3/certificate")
    }
    if ("deb" !in without) {
        val deb = releaseVersion.replace("-SNAPSHOT", "~snapshot") + "-1_all.deb"
        for (p in listOf("tegami-node" to "tegami-daemon", "tegami-mail" to "tegami-mail")) {
            dependsOn(":${p.second}:deb")
            from("${p.second}/build/distributions/${p.first}_$deb")
        }
    }
    if ("android" !in without) {
        from(releaseApk)
    }
    if ("windows" !in without) {
        from(releaseWindows)
    }
    duplicatesStrategy = DuplicatesStrategy.FAIL
    // locals only: the action must not refer to the script (configuration cache)
    val left = without.sorted()
    outputs.upToDateWhen { false }
    doLast {
        val dir = destinationDir
        val files = dir.listFiles()!!.filter { it.isFile }.sortedBy { it.name }
        // as sha256sum writes it
        File(dir, "SHA256SUMS").writeText(files.joinToString("") { f ->
            MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) } + "  ${f.name}\n"
        })
        logger.lifecycle("\n$dir:")
        files.forEach { logger.lifecycle("  %-48s %,12d".format(it.name, it.length())) }
        logger.lifecycle("  SHA256SUMS")
        if (left.isNotEmpty()) {
            logger.lifecycle("Left out: ${left.joinToString(", ")}")
        }
    }
}
