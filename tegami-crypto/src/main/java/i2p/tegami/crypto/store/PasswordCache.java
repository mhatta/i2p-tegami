/*
 * Copyright (C) 2009  HungryHobo@mail.i2p
 * Copyright (C) 2026  Masayuki Hatta <mhatta@mhatta.org>
 *
 * This file is part of I2P-Tegami. It is derived from I2P-Bote.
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

package i2p.tegami.crypto.store;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import i2p.tegami.crypto.Bytes;

/**
 * Keeps the password, and the master key derived from it, in memory so the
 * user doesn't have to re-enter it, and forgets both after a period without use.
 * <p>
 * Ported from I2P-Bote's {@code i2p.bote.fileencryption.PasswordCache}. Changes:
 * <ul>
 * <li>No dependency on I2P: the expiry check runs on a plain daemon thread and
 *     the clock can be replaced for tests.</li>
 * <li>The key is derived with Argon2id ({@link MasterKey}) instead of scrypt.</li>
 * <li>{@code derivparams} is authoritative: in Tegami the stored files do not
 *     carry their own salt, so an existing file is never replaced just because
 *     the default cost parameters changed (Bote regenerated it). Changing the
 *     parameters is a password change, which re-encrypts every file.</li>
 * <li>The password-less mode (Bote's default password) is gone: without a
 *     password the platform layer keeps a random master key in the OS key store
 *     (spec 10.1).</li>
 * </ul>
 */
public class PasswordCache implements PasswordHolder {
    private static final long CHECK_INTERVAL_MILLIS = 60_000;
    private static final Logger LOG = Logger.getLogger(PasswordCache.class.getName());

    private final File derivParamsFile;
    private final Duration cacheDuration;
    private final SecureRandom random;
    private final LongSupplier clock;
    private final List<PasswordCacheListener> cacheListeners = new CopyOnWriteArrayList<>();

    private byte[] password;
    private MasterKey masterKey;
    private long lastReset;
    private Thread expiryThread;

    /**
     * @param derivParamsFile the {@code derivparams} file (spec 10.1)
     * @param cacheDuration   how long the password is kept without being used
     */
    public PasswordCache(File derivParamsFile, Duration cacheDuration) {
        this(derivParamsFile, cacheDuration, new SecureRandom(), System::currentTimeMillis);
    }

    /** For tests: injectable random source and clock (milliseconds). */
    public PasswordCache(File derivParamsFile, Duration cacheDuration, SecureRandom random, LongSupplier clock) {
        this.derivParamsFile = derivParamsFile;
        this.cacheDuration = cacheDuration;
        this.random = random;
        this.clock = clock;
        this.lastReset = clock.getAsLong();
    }

    /**
     * Sets the password and calls {@code passwordProvided} on all
     * {@link PasswordCacheListener}s. The cache takes ownership of the array
     * and zeroizes it when the password is cleared.
     */
    public void setPassword(byte[] password) {
        synchronized (this) {
            resetExpiration();
            if (this.password != null && this.password != password) {
                Bytes.zeroize(this.password);
            }
            this.password = password;
            // clear the old key
            if (masterKey != null) {
                masterKey.destroy();
                masterKey = null;
            }
        }

        for (PasswordCacheListener listener : cacheListeners) {
            listener.passwordProvided();
        }
    }

    /**
     * Reads the salt and Argon2id parameters from {@code derivparams}, or creates
     * the file with default parameters and a new salt if it doesn't exist, then
     * derives the master key.
     */
    private void createMasterKey() throws IOException {
        KdfParameters params;
        if (derivParamsFile.exists()) {
            params = KdfParameters.decode(Files.readAllBytes(derivParamsFile.toPath()));
        } else {
            params = KdfParameters.generateDefault(random);
            writeDerivParams(params);
        }
        masterKey = MasterKey.derive(password, params);
    }

    private void writeDerivParams(KdfParameters params) throws IOException {
        File dir = derivParamsFile.getAbsoluteFile().getParentFile();
        if (dir != null) {
            Files.createDirectories(dir.toPath());
        }
        File tmp = new File(derivParamsFile.getPath() + ".tmp");
        Files.write(tmp.toPath(), params.encode(), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
        try {
            Files.setPosixFilePermissions(tmp.toPath(), PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException e) {
            // not a POSIX file system (Windows); rely on the directory's permissions
        }
        Files.move(tmp.toPath(), derivParamsFile.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * Returns a copy of the cached password, or {@code null} if it is not in the cache.
     */
    @Override
    public synchronized byte[] getPassword() {
        resetExpiration();
        return password == null ? null : password.clone();
    }

    /**
     * Returns the master key, deriving it on first use. The cache owns the
     * returned object and destroys it when the password is cleared; callers
     * must not destroy it themselves.
     *
     * @throws PasswordException if no password is in the cache
     */
    @Override
    public synchronized MasterKey getKey() throws IOException, PasswordException {
        resetExpiration();
        if (password == null) {
            throw new PasswordException("password not in cache");
        }
        if (masterKey == null) {
            createMasterKey();
        }
        return masterKey;
    }

    private void resetExpiration() {
        lastReset = clock.getAsLong();
    }

    /** Returns {@code true} if the password is currently cached. */
    public synchronized boolean isPasswordInCache() {
        return password != null;
    }

    /**
     * Clears the password if it is in the cache,
     * and fires {@link PasswordCacheListener}s.
     */
    public void clear() {
        synchronized (this) {
            if (password == null) {
                return;
            }
            Bytes.zeroize(password);
            password = null;
            if (masterKey != null) {
                masterKey.destroy();
                masterKey = null;
            }
        }

        for (PasswordCacheListener listener : cacheListeners) {
            listener.passwordCleared();
        }
    }

    public void addPasswordCacheListener(PasswordCacheListener listener) {
        cacheListeners.add(listener);
    }

    public void removePasswordCacheListener(PasswordCacheListener listener) {
        cacheListeners.remove(listener);
    }

    /**
     * Clears the password if neither {@link #getPassword()} nor {@link #getKey()}
     * has been called for {@code cacheDuration}. Called once a minute by the
     * thread that {@link #start()} launches; tests call it directly.
     */
    public void checkExpiry() {
        boolean expired;
        synchronized (this) {
            expired = password != null && clock.getAsLong() > lastReset + cacheDuration.toMillis();
        }
        if (expired) {
            clear();
        }
    }

    /** Starts the background thread that expires the password. */
    public synchronized void start() {
        if (expiryThread != null) {
            return;
        }
        expiryThread = new Thread(this::run, "PasswordCache");
        expiryThread.setDaemon(true);
        expiryThread.start();
    }

    /** Stops the background thread and clears the password. */
    public void stop() {
        Thread t;
        synchronized (this) {
            t = expiryThread;
            expiryThread = null;
        }
        if (t != null) {
            t.interrupt();
        }
        clear();
    }

    private void run() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                Thread.sleep(CHECK_INTERVAL_MILLIS);
            } catch (InterruptedException e) {
                break;
            }
            try {
                checkExpiry();
            } catch (RuntimeException e) { // keep the thread running
                LOG.log(Level.SEVERE, "Exception caught in PasswordCache loop", e);
            }
        }
    }
}
