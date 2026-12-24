// tegami-daemon: the headless node for built-in and other always-on nodes
// (implementation plan, M5), and the measurement tool for the I2P test
// network (implementation plan, section 6).
//
//   ./gradlew :tegami-daemon:installDist
//   tegami-daemon/build/install/tegami-node/bin/tegami-node --config tegami.conf
//   tegami-daemon/build/install/tegami-node/bin/tegami-measure pow
//   ./gradlew :tegami-daemon:nodePackage    with its own Java runtime, below
//   ./gradlew :tegami-daemon:deb            a .deb for Debian and Ubuntu, below

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream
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
            from(rootProject.files("LICENSE", "THIRD-PARTY.md"))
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

@DisableCachingByDefault(because = "quick to build, and needs dpkg-deb")
abstract class DebPackage @Inject constructor(
    private val exec: ExecOperations,
    private val fs: FileSystemOperations,
) : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val libDir: DirectoryProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val debDir: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val builtinNodes: RegularFileProperty

    @get:Input
    abstract val debVersion: Property<String>

    @get:Input
    abstract val sourceDateEpoch: Property<String>

    @get:OutputFile
    abstract val debFile: RegularFileProperty

    @get:Internal
    abstract val treeDir: DirectoryProperty

    @TaskAction
    fun run() {
        val tree = treeDir.get().asFile
        fs.delete { delete(tree) }
        val src = debDir.get().asFile
        fun put(from: File, to: String, mode: String = "rw-r--r--", gzip: Boolean = false) {
            val dest = File(tree, to)
            dest.parentFile.mkdirs()
            if (gzip) {
                // no name and no time in the header (gzip -9n)
                dest.outputStream().use { out ->
                    object : GZIPOutputStream(out) {
                        init {
                            def.setLevel(Deflater.BEST_COMPRESSION)
                        }
                    }.use { it.write(from.readBytes()) }
                }
                // header as gzip -9n writes it: "maximum compression", Unix
                val bytes = dest.readBytes()
                bytes[8] = 2
                bytes[9] = 3
                dest.writeBytes(bytes)
            } else {
                from.copyTo(dest, overwrite = true)
            }
            Files.setPosixFilePermissions(dest.toPath(), PosixFilePermissions.fromString(mode))
        }
        val exe = "rwxr-xr-x"
        libDir.get().asFile.listFiles()!!.filter { it.name.endsWith(".jar") }.sorted().forEach {
            put(it, "usr/share/tegami-node/lib/" + it.name)
        }
        put(File(src, "tegami-node"), "usr/bin/tegami-node", exe)
        put(File(src, "tegami-measure"), "usr/bin/tegami-measure", exe)
        put(File(src, "tegami.conf"), "etc/tegami/tegami.conf")
        put(File(src, "tegami-node.service"), "usr/lib/systemd/system/tegami-node.service")
        put(builtinNodes.get().asFile, "usr/share/tegami-node/builtin-nodes.txt")
        put(File(src, "tegami-node.1"), "usr/share/man/man1/tegami-node.1.gz", gzip = true)
        put(File(src, "tegami-measure.1"), "usr/share/man/man1/tegami-measure.1.gz", gzip = true)
        put(File(src, "copyright"), "usr/share/doc/tegami-node/copyright")
        put(File(src, "lintian-overrides"), "usr/share/lintian/overrides/tegami-node")
        val version = debVersion.get()
        val date = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss Z", Locale.ROOT).format(
            Instant.ofEpochSecond(sourceDateEpoch.get().toLong()).atOffset(ZoneOffset.UTC))
        val changelog = File(temporaryDir, "changelog.Debian")
        changelog.writeText("tegami-node ($version) unstable; urgency=medium\n\n" +
            "  * Built from the upstream sources; see the project's history for changes.\n\n" +
            " -- Masayuki Hatta <mhatta@mhatta.org>  $date\n", Charsets.UTF_8)
        put(changelog, "usr/share/doc/tegami-node/changelog.Debian.gz", gzip = true)

        // DEBIAN/: md5sums and Installed-Size over everything put so far
        val files = tree.walkTopDown().filter { it.isFile }.sortedBy { it.relativeTo(tree).path }.toList()
        val md5 = files.joinToString("") { f ->
            val d = MessageDigest.getInstance("MD5").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
            "$d  ${f.relativeTo(tree).path}\n"
        }
        val dirs = tree.walkTopDown().count { it.isDirectory } - 1
        val sizeKiB = files.sumOf { (it.length() + 1023) / 1024 } + dirs
        val control = File(src, "control").readText()
            .replace("@VERSION@", version).replace("@SIZE@", sizeKiB.toString())
        File(tree, "DEBIAN").mkdirs()
        File(tree, "DEBIAN/control").writeText(control, Charsets.UTF_8)
        File(tree, "DEBIAN/md5sums").writeText(md5, Charsets.UTF_8)
        put(File(src, "conffiles"), "DEBIAN/conffiles")
        for (script in listOf("postinst", "prerm", "postrm")) {
            put(File(src, script), "DEBIAN/$script", exe)
        }
        for (f in listOf("DEBIAN/control", "DEBIAN/md5sums")) {
            Files.setPosixFilePermissions(File(tree, f).toPath(), PosixFilePermissions.fromString("rw-r--r--"))
        }
        tree.walkTopDown().filter { it.isDirectory }.forEach {
            Files.setPosixFilePermissions(it.toPath(), PosixFilePermissions.fromString("rwxr-xr-x"))
        }

        val out = debFile.get().asFile
        out.parentFile.mkdirs()
        exec.exec {
            executable = "dpkg-deb"
            // file times are clamped to SOURCE_DATE_EPOCH: the same commit gives the same .deb
            environment("SOURCE_DATE_EPOCH", sourceDateEpoch.get())
            args("--root-owner-group", "-Zxz", "--build", tree.absolutePath, out.absolutePath)
        }
    }
}

// Debian versions sort "~" before anything, so a snapshot comes before its release.
val debianVersion = project.version.toString().replace("-SNAPSHOT", "~snapshot") + "-1"

val deb by tasks.registering(DebPackage::class) {
    description = "A .deb of the node for Debian and Ubuntu (needs dpkg-deb)."
    group = "distribution"
    dependsOn(tasks.installDist)
    libDir.set(layout.buildDirectory.dir("install/tegami-node/lib"))
    debDir.set(layout.projectDirectory.dir("src/deb"))
    builtinNodes.set(rootProject.layout.projectDirectory.file("tegami-plugin/src/plugin/builtin-nodes.txt"))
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
