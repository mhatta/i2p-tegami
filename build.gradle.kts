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
