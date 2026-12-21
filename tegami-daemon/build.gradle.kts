// tegami-daemon: the headless node for built-in and other always-on nodes
// (implementation plan, M5), and the measurement tool for the I2P test
// network (implementation plan, section 6).
//
//   ./gradlew :tegami-daemon:installDist
//   tegami-daemon/build/install/tegami-node/bin/tegami-node --config tegami.conf
//   tegami-daemon/build/install/tegami-node/bin/tegami-measure pow
//   ./gradlew :tegami-daemon:nodePackage    with its own Java runtime, below

import javax.inject.Inject
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault

plugins {
    application
}

description = "I2P-Tegami headless node and measurement tool"

dependencies {
    implementation(project(":tegami-dht"))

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

distributions {
    main {
        contents {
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

/** Runs jpackage --type app-image on the installed distribution. */
@DisableCachingByDefault(because = "jpackage output is not reproducible")
abstract class AppImage @Inject constructor(
    private val exec: ExecOperations,
    private val fs: FileSystemOperations,
) : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val libDir: DirectoryProperty

    @get:Input
    abstract val mainJar: Property<String>

    @get:Input
    abstract val appVersion: Property<String>

    @get:Input
    abstract val jpackage: Property<String>

    @get:Input
    abstract val windows: Property<Boolean>

    @get:OutputDirectory
    abstract val destination: DirectoryProperty

    @get:Internal
    abstract val workDir: DirectoryProperty

    @TaskAction
    fun run() {
        val dest = destination.get().asFile
        fs.delete { delete(dest) }
        val work = workDir.get().asFile
        work.mkdirs()
        // the second launcher, for the measurement tool
        val measure = File(work, "tegami-measure.properties")
        measure.writeText("main-class=i2p.tegami.daemon.MeasureMain\n" +
            (if (windows.get()) "win-console=true\n" else ""), Charsets.ISO_8859_1)
        val args = mutableListOf(
            "--type", "app-image",
            "--name", "tegami-node",
            "--app-version", appVersion.get(),
            "--vendor", "I2P-Tegami",
            "--description", "I2P-Tegami headless node",
            "--input", libDir.get().asFile.absolutePath,
            "--main-jar", mainJar.get(),
            "--main-class", "i2p.tegami.daemon.NodeMain",
            "--add-launcher", "tegami-measure=" + measure.absolutePath,
            // jdeps on the lib/ jars, plus what I2P may load by reflection
            "--add-modules", "java.base,java.logging,java.naming,java.management,jdk.httpserver,jdk.crypto.ec",
            "--java-options", "-Xmx256m",
            "--dest", dest.absolutePath,
        )
        if (windows.get()) {
            // a console program: its log goes to the console or to the service
            // wrapper, and Ctrl+C stops it cleanly
            args.add("--win-console")
        }
        exec.exec {
            executable = jpackage.get()
            args(args)
        }
    }
}

val isWindows = System.getProperty("os.name").startsWith("Windows")
val osName = when {
    isWindows -> "windows"
    System.getProperty("os.name").startsWith("Mac") -> "macos"
    else -> "linux"
}
val arch = when (val a = System.getProperty("os.arch")) {
    "amd64", "x86_64" -> "x64"
    "aarch64", "arm64" -> "aarch64"
    else -> a
}

val appImage by tasks.registering(AppImage::class) {
    description = "The node with its own Java runtime, as a directory (jpackage)."
    dependsOn(tasks.installDist)
    libDir.set(layout.buildDirectory.dir("install/tegami-node/lib"))
    mainJar.set(tasks.jar.flatMap { it.archiveFileName })
    // jpackage takes at most three numbers
    appVersion.set(project.version.toString().removeSuffix("-SNAPSHOT"))
    jpackage.set(File(System.getProperty("java.home"), "bin/jpackage" + if (isWindows) ".exe" else "").absolutePath)
    windows.set(isWindows)
    destination.set(layout.buildDirectory.dir("jpackage/image"))
    workDir.set(layout.buildDirectory.dir("jpackage/work"))
}

val nodePackage by tasks.registering(Zip::class) {
    description = "The node with its own Java runtime, as a zip for this system."
    group = "distribution"
    archiveFileName.set("tegami-node-${project.version}-$osName-$arch.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    into("tegami-node") {
        from(appImage.flatMap { it.destination.dir("tegami-node") })
        from("src/dist") {
            include("conf/**")
            if (isWindows) include("windows/**") else include("systemd/**")
        }
        from(rootProject.file("LICENSE"))
        // launchers and the runtime's programs must stay executable
        eachFile {
            if (relativePath.segments.size >= 2 && relativePath.segments[relativePath.segments.size - 2] == "bin" ||
                    name == "jspawnhelper" || name.endsWith(".so")) {
                permissions { unix("0755") }
            }
        }
    }
}
