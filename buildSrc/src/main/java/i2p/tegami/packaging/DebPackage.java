/*
 * Copyright (C) 2026  Masayuki Hatta <mhatta@mhatta.org>
 *
 * This file is part of I2P-Tegami.
 *
 * I2P-Tegami is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * I2P-Tegami is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with I2P-Tegami.  If not, see <https://www.gnu.org/licenses/>.
 */

package i2p.tegami.packaging;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;

import javax.inject.Inject;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.process.ExecOperations;
import org.gradle.work.DisableCachingByDefault;

/**
 * A .deb for Debian and Ubuntu with the program's jars in
 * /usr/share/PACKAGE/lib and Java from the system. Not a package for the
 * Debian archive, which would depend on Debian's libraries instead of
 * carrying them. Needs dpkg-deb, so it is not part of assemble; CI builds it
 * and runs lintian. The same commit gives the same .deb.
 *
 * <p>From {@code debDir} come {@code control} (with {@code @VERSION@} and
 * {@code @SIZE@}), {@code copyright}, {@code lintian-overrides}, every
 * {@code *.1} as a manual page, and, where they exist, {@code conffiles},
 * {@code postinst}, {@code prerm} and {@code postrm}. Everything else is
 * named with {@link #put} and {@link #program}.
 */
@DisableCachingByDefault(because = "quick to build, and needs dpkg-deb")
public abstract class DebPackage extends DefaultTask {
    private static final String FILE = "rw-r--r--";
    private static final String EXECUTABLE = "rwxr-xr-x";

    @Inject
    protected abstract ExecOperations getExec();

    @Inject
    protected abstract FileSystemOperations getFs();

    @Input
    public abstract Property<String> getPackageName();

    /** The Debian version, with the revision. */
    @Input
    public abstract Property<String> getDebVersion();

    @Input
    public abstract Property<String> getSourceDateEpoch();

    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getLibDir();

    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getDebDir();

    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getOthers();

    /** Mode, place in the package and file, separated by tabs. */
    @Input
    public abstract ListProperty<String> getPlaces();

    @OutputFile
    public abstract RegularFileProperty getDebFile();

    @Internal
    public abstract DirectoryProperty getTreeDir();

    public void put(File from, String to) {
        getOthers().from(from);
        getPlaces().add(FILE + "\t" + to + "\t" + from);
    }

    public void program(File from, String to) {
        getOthers().from(from);
        getPlaces().add(EXECUTABLE + "\t" + to + "\t" + from);
    }

    @TaskAction
    public void run() throws IOException {
        Path tree = getTreeDir().get().getAsFile().toPath();
        getFs().delete(d -> d.delete(tree));
        Path src = getDebDir().get().getAsFile().toPath();
        String name = getPackageName().get();
        String version = getDebVersion().get();
        for (Path jar : list(getLibDir().get().getAsFile().toPath(), ".jar")) {
            write(tree, "usr/share/" + name + "/lib/" + jar.getFileName(), Files.readAllBytes(jar), FILE);
        }
        for (String place : getPlaces().get()) {
            String[] p = place.split("\t", 3);
            write(tree, p[1], Files.readAllBytes(Path.of(p[2])), p[0]);
        }
        for (Path man : list(src, ".1")) {
            write(tree, "usr/share/man/man1/" + man.getFileName() + ".gz", gzip(Files.readAllBytes(man)), FILE);
        }
        String doc = "usr/share/doc/" + name + "/";
        write(tree, doc + "copyright", Files.readAllBytes(src.resolve("copyright")), FILE);
        write(tree, "usr/share/lintian/overrides/" + name, Files.readAllBytes(src.resolve("lintian-overrides")), FILE);
        String date = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss Z", Locale.ROOT).format(
                Instant.ofEpochSecond(Long.parseLong(getSourceDateEpoch().get())).atOffset(ZoneOffset.UTC));
        write(tree, doc + "changelog.Debian.gz", gzip((name + " (" + version + ") unstable; urgency=medium\n\n"
                + "  * Built from the upstream sources; see the project's history for changes.\n\n"
                + " -- Masayuki Hatta <mhatta@mhatta.org>  " + date + "\n").getBytes(StandardCharsets.UTF_8)), FILE);

        // DEBIAN/: md5sums and Installed-Size over everything put so far
        StringBuilder md5 = new StringBuilder();
        long size = -1; // the tree itself does not count
        try (Stream<Path> all = Files.walk(tree)) {
            for (Path p : all.sorted(Comparator.comparing(p -> tree.relativize(p).toString())).toList()) {
                if (Files.isDirectory(p)) {
                    size++;
                } else {
                    byte[] data = Files.readAllBytes(p);
                    size += (data.length + 1023) / 1024;
                    md5.append(md5(data)).append("  ").append(tree.relativize(p)).append('\n');
                }
            }
        }
        write(tree, "DEBIAN/control", Files.readString(src.resolve("control")).replace("@VERSION@", version)
                .replace("@SIZE@", Long.toString(size)).getBytes(StandardCharsets.UTF_8), FILE);
        write(tree, "DEBIAN/md5sums", md5.toString().getBytes(StandardCharsets.UTF_8), FILE);
        for (String f : List.of("conffiles", "postinst", "prerm", "postrm")) {
            if (Files.exists(src.resolve(f))) {
                write(tree, "DEBIAN/" + f, Files.readAllBytes(src.resolve(f)), f.equals("conffiles") ? FILE : EXECUTABLE);
            }
        }
        try (Stream<Path> all = Files.walk(tree)) {
            for (Path p : all.filter(Files::isDirectory).toList()) {
                Files.setPosixFilePermissions(p, PosixFilePermissions.fromString(EXECUTABLE));
            }
        }

        File out = getDebFile().get().getAsFile();
        Files.createDirectories(out.toPath().getParent());
        getExec().exec(e -> {
            e.setExecutable("dpkg-deb");
            // file times are clamped to SOURCE_DATE_EPOCH
            e.environment("SOURCE_DATE_EPOCH", getSourceDateEpoch().get());
            e.args("--root-owner-group", "-Zxz", "--build", tree.toString(), out.getAbsolutePath());
        });
    }

    private static List<Path> list(Path dir, String ending) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return new ArrayList<>(s.filter(p -> p.getFileName().toString().endsWith(ending)).sorted().toList());
        }
    }

    private static void write(Path tree, String to, byte[] data, String mode) throws IOException {
        Path p = tree.resolve(to);
        Files.createDirectories(p.getParent());
        Files.write(p, data);
        Files.setPosixFilePermissions(p, PosixFilePermissions.fromString(mode));
    }

    /** As gzip -9n: no name and no time. */
    private static byte[] gzip(byte[] data) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (OutputStream out = new GZIPOutputStream(b) {
            {
                def.setLevel(Deflater.BEST_COMPRESSION);
            }
        }) {
            out.write(data);
        }
        byte[] z = b.toByteArray();
        z[8] = 2; // "maximum compression"
        z[9] = 3; // Unix
        return z;
    }

    private static String md5(byte[] data) {
        try {
            return String.format("%032x", new BigInteger(1, MessageDigest.getInstance("MD5").digest(data)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
