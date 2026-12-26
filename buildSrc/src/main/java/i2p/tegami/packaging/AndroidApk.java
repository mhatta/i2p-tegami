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
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.zip.GZIPOutputStream;

import javax.inject.Inject;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.TaskAction;
import org.gradle.process.ExecOperations;
import org.gradle.work.DisableCachingByDefault;

/**
 * The Android app, built in its own Gradle build (android/) and signed. The
 * names and the way of signing are those F-Droid expects; see
 * android/README.md.
 */
@DisableCachingByDefault(because = "another Gradle build, and a signature")
public abstract class AndroidApk extends DefaultTask {
    /** F-Droid says that later ones can make a signature it cannot copy. */
    private static final String BUILD_TOOLS = "34.0.0";

    @Inject
    protected abstract ExecOperations getExec();

    @Input
    public abstract Property<String> getVersion();

    @Internal
    public abstract DirectoryProperty getRepository();

    /** The installation of the Gradle that runs this build. */
    @Internal
    public abstract Property<String> getGradle();

    /** A key store file; "~/" is expanded. */
    @Internal
    public abstract Property<String> getKeystore();

    @Internal
    public abstract Property<String> getKeystorePassword();

    /** Only for a key store whose key has a password of its own. */
    @Internal
    public abstract Property<String> getKeyPassword();

    @OutputDirectory
    public abstract DirectoryProperty getDestination();

    @TaskAction
    public void run() throws IOException {
        List<String> missing = new ArrayList<>();
        if (!getKeystore().isPresent()) {
            missing.add("tegami.android.keystore (TEGAMI_ANDROID_KEYSTORE)");
        }
        if (!getKeystorePassword().isPresent()) {
            missing.add("tegami.android.keystorePassword (TEGAMI_ANDROID_KEYSTORE_PASSWORD)");
        }
        if (!missing.isEmpty()) {
            throw new GradleException("not set: " + String.join(", ", missing)
                    + ". Give them as -P properties or environment variables, or leave the app out with"
                    + " -Ptegami.release.without=android");
        }
        String k = getKeystore().get();
        File keystore = new File(k.startsWith("~/") ? System.getProperty("user.home") + k.substring(1) : k);
        if (!keystore.isFile()) {
            throw new GradleException("key store not found: " + keystore);
        }
        File repository = getRepository().get().getAsFile();
        File apksigner = new File(sdk(repository), "build-tools/" + BUILD_TOOLS + "/apksigner" + (AppImage.WINDOWS ? ".bat" : ""));
        if (!apksigner.isFile()) {
            throw new GradleException("no " + apksigner + "; install it with: sdkmanager 'build-tools;" + BUILD_TOOLS + "'");
        }

        getExec().exec(e -> {
            e.setWorkingDir(repository);
            e.setExecutable(new File(getGradle().get(), "bin/gradle" + (AppImage.WINDOWS ? ".bat" : "")).getAbsolutePath());
            // no daemon, and nothing for it to know of the keys
            e.getEnvironment().keySet().removeIf(v -> v.startsWith("TEGAMI_"));
            e.args("--no-daemon", "-p", "android", ":app:assembleRelease", "-Ptegami.version=" + getVersion().get());
        });

        File outputs = new File(repository, "android/app/build/outputs");
        File dest = getDestination().get().getAsFile();
        Files.createDirectories(dest.toPath());
        String name = "tegami-android-" + getVersion().get();
        File apk = new File(dest, name + ".apk");
        getExec().exec(e -> {
            e.setExecutable(apksigner.getAbsolutePath());
            // the passwords in its environment, not on its command line, which others can read
            e.environment("TEGAMI_KS_PASS", getKeystorePassword().get());
            e.environment("TEGAMI_KEY_PASS", getKeyPassword().getOrElse(getKeystorePassword().get()));
            e.args("sign", "--ks", keystore.getAbsolutePath(), "--ks-pass", "env:TEGAMI_KS_PASS",
                    "--key-pass", "env:TEGAMI_KEY_PASS",
                    // it would add files, and F-Droid could not copy the signature
                    "--v1-signing-enabled", "false", "--v4-signing-enabled", "false", "--out", apk.getAbsolutePath(),
                    new File(outputs, "apk/release/app-release-unsigned.apk").getAbsolutePath());
        });
        getExec().exec(e -> {
            e.setExecutable(apksigner.getAbsolutePath());
            e.args("verify", "--print-certs", apk.getAbsolutePath());
        });
        // turns the lines of a stack trace back into those of the source; large, and easily packed
        try (OutputStream out = new GZIPOutputStream(new FileOutputStream(new File(dest, name + "-mapping.txt.gz")))) {
            Files.copy(new File(outputs, "mapping/release/mapping.txt").toPath(), out);
        }
    }

    /** Where the Android build looks for the SDK. */
    private static File sdk(File repository) throws IOException {
        File local = new File(repository, "android/local.properties");
        if (local.isFile()) {
            Properties p = new Properties();
            try (InputStream in = new FileInputStream(local)) {
                p.load(in);
            }
            if (p.getProperty("sdk.dir") != null) {
                return new File(p.getProperty("sdk.dir"));
            }
        }
        for (String v : List.of("ANDROID_HOME", "ANDROID_SDK_ROOT")) {
            if (System.getenv(v) != null && !System.getenv(v).isEmpty()) {
                return new File(System.getenv(v));
            }
        }
        throw new GradleException("no Android SDK: set ANDROID_HOME, or sdk.dir in android/local.properties");
    }
}
