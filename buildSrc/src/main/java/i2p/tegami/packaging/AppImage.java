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

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.inject.Inject;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.process.ExecOperations;
import org.gradle.work.DisableCachingByDefault;

/**
 * A program with its own Java runtime, as a directory: jpackage --type
 * app-image on the installed distribution. jpackage makes an image for the
 * system it runs on. Not part of assemble: it is slow, and its output is not
 * reproducible.
 */
@DisableCachingByDefault(because = "jpackage output is not reproducible")
public abstract class AppImage extends DefaultTask {
    public static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");

    /** The system and processor, as in the names of the packages: windows-x64. */
    public static String system() {
        String os = WINDOWS ? "windows" : System.getProperty("os.name").startsWith("Mac") ? "macos" : "linux";
        String arch = System.getProperty("os.arch");
        return os + "-" + switch (arch) {
            case "amd64", "x86_64" -> "x64";
            case "arm64" -> "aarch64";
            default -> arch;
        };
    }

    @Inject
    protected abstract ExecOperations getExec();

    @Inject
    protected abstract FileSystemOperations getFs();

    @Input
    public abstract Property<String> getProgram();

    @Input
    public abstract Property<String> getProgramDescription();

    @Input
    public abstract Property<String> getMainClass();

    /** More launchers in the image: name and main class. */
    @Input
    public abstract MapProperty<String, String> getLaunchers();

    @Input
    public abstract ListProperty<String> getJavaOptions();

    @Input
    public abstract Property<String> getAppVersion();

    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getLibDir();

    @Input
    public abstract Property<String> getMainJar();

    @OutputDirectory
    public abstract DirectoryProperty getDestination();

    @Internal
    public abstract DirectoryProperty getWorkDir();

    @TaskAction
    public void run() throws IOException {
        File dest = getDestination().get().getAsFile();
        getFs().delete(d -> d.delete(dest));
        File work = getWorkDir().get().getAsFile();
        Files.createDirectories(work.toPath());
        List<String> args = new ArrayList<>(List.of(
                "--type", "app-image",
                "--name", getProgram().get(),
                // jpackage takes at most three numbers
                "--app-version", getAppVersion().get().replace("-SNAPSHOT", ""),
                "--vendor", "I2P-Tegami",
                "--description", getProgramDescription().get(),
                "--input", getLibDir().get().getAsFile().getAbsolutePath(),
                "--main-jar", getMainJar().get(),
                "--main-class", getMainClass().get(),
                // jdeps on the lib/ jars, plus what I2P may load by reflection
                "--add-modules", "java.base,java.logging,java.naming,java.management,jdk.httpserver,jdk.crypto.ec",
                "--dest", dest.getAbsolutePath()));
        for (String o : getJavaOptions().get()) {
            args.addAll(List.of("--java-options", o));
        }
        for (Map.Entry<String, String> l : getLaunchers().get().entrySet()) {
            File f = new File(work, l.getKey() + ".properties");
            Files.writeString(f.toPath(), "main-class=" + l.getValue() + "\n" + (WINDOWS ? "win-console=true\n" : ""),
                    StandardCharsets.ISO_8859_1);
            args.addAll(List.of("--add-launcher", l.getKey() + "=" + f.getAbsolutePath()));
        }
        if (WINDOWS) {
            // a console program: its log goes to the console or to a service
            // wrapper, and Ctrl+C stops it cleanly
            args.add("--win-console");
        }
        getExec().exec(e -> {
            e.setExecutable(new File(System.getProperty("java.home"), "bin/jpackage" + (WINDOWS ? ".exe" : "")).getAbsolutePath());
            e.args(args);
        });
    }
}
