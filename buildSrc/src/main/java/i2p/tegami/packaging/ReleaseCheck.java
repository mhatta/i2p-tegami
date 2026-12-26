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
import java.util.ArrayList;
import java.util.List;

import javax.inject.Inject;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.process.ExecOperations;
import org.gradle.work.DisableCachingByDefault;

/**
 * Stops a release that would not be what its number says: the version has to
 * be a real one, the sources those of its tag, and the notes written. It
 * names everything that is wrong at once.
 */
@DisableCachingByDefault(because = "looks at the state of the repository")
public abstract class ReleaseCheck extends DefaultTask {
    @Inject
    protected abstract ExecOperations getExec();

    @Input
    public abstract Property<String> getVersion();

    /** Whether this is only to try the build: then nothing here matters. */
    @Input
    public abstract Property<Boolean> getTrial();

    /** Files that have to exist, from the root of the repository. */
    @Input
    public abstract ListProperty<String> getNotes();

    /** Settings that are needed and not there. */
    @Input
    public abstract ListProperty<String> getMissing();

    @Internal
    public abstract DirectoryProperty getRepository();

    @TaskAction
    public void run() {
        String version = getVersion().get();
        if (!getMissing().get().isEmpty()) {
            throw new GradleException("not set: " + String.join(", ", getMissing().get())
                    + ".\nGive them as environment variables or -P properties, or leave parts out, such as"
                    + " -Ptegami.release.without=android,windows");
        }
        if (getTrial().get()) {
            getLogger().lifecycle("A trial of {}: do not publish these files.", version);
            return;
        }
        List<String> wrong = new ArrayList<>();
        if (!version.matches("\\d+\\.\\d+\\.\\d+")) {
            wrong.add("tegami.version is " + version + ", not a release");
        }
        if (!git("status", "--porcelain").isEmpty()) {
            wrong.add("there are changes that are not committed");
        }
        if (!List.of(git("tag", "--points-at", "HEAD").split("\n")).contains("v" + version)) {
            wrong.add("the commit does not have the tag v" + version);
        }
        for (String n : getNotes().get()) {
            if (!new File(getRepository().get().getAsFile(), n).isFile()) {
                wrong.add("there is no " + n);
            }
        }
        if (!wrong.isEmpty()) {
            throw new GradleException("Not ready for a release:\n- " + String.join("\n- ", wrong)
                    + "\nTo try the build all the same: -Ptegami.release.trial=true");
        }
    }

    private String git(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        getExec().exec(e -> {
            e.setWorkingDir(getRepository().get().getAsFile());
            e.setExecutable("git");
            e.args((Object[]) args);
            e.setStandardOutput(out);
        });
        return out.toString(StandardCharsets.UTF_8).strip();
    }
}
