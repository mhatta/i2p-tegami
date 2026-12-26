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
import java.nio.charset.StandardCharsets;

import javax.inject.Inject;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.TaskAction;
import org.gradle.process.ExecOperations;
import org.gradle.work.DisableCachingByDefault;

/**
 * The packages for Windows, which only Windows can build: those that CI made
 * of this very commit, fetched with GitHub's {@code gh}.
 */
@DisableCachingByDefault(because = "downloads")
public abstract class WindowsPackages extends DefaultTask {
    @Inject
    protected abstract ExecOperations getExec();

    @Inject
    protected abstract FileSystemOperations getFs();

    /** The programs, whose artifacts are called PROGRAM-windows-x64. */
    @Input
    public abstract ListProperty<String> getPrograms();

    @Input
    public abstract Property<String> getVersion();

    @Internal
    public abstract DirectoryProperty getRepository();

    @OutputDirectory
    public abstract DirectoryProperty getDestination();

    @TaskAction
    public void run() {
        File dest = getDestination().get().getAsFile();
        getFs().delete(d -> d.delete(dest));
        String commit = output("git", "rev-parse", "HEAD");
        String id = output("gh", "run", "list", "--workflow", "ci.yml", "--commit", commit, "--event", "push", "--status", "success",
                "--limit", "1", "--json", "databaseId", "--jq", ".[0].databaseId // empty");
        if (!id.matches("\\d+")) {
            throw new GradleException("CI has no successful run of " + commit
                    + " yet. Push it and wait, or leave these packages out with -Ptegami.release.without=windows");
        }
        for (String p : getPrograms().get()) {
            output("gh", "run", "download", id, "--name", p + "-windows-x64", "--dir", dest.getAbsolutePath());
            File zip = new File(dest, p + "-" + getVersion().get() + "-windows-x64.zip");
            if (!zip.isFile()) {
                throw new GradleException("CI made no " + zip.getName());
            }
        }
    }

    private String output(String... command) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        getExec().exec(e -> {
            e.setWorkingDir(getRepository().get().getAsFile());
            e.commandLine((Object[]) command);
            e.setStandardOutput(out);
        });
        return out.toString(StandardCharsets.UTF_8).strip();
    }
}
