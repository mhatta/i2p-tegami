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

package i2p.tegami.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import i2p.tegami.crypto.DecryptionException;
import i2p.tegami.crypto.store.KdfParameters;
import i2p.tegami.crypto.store.MasterKey;
import i2p.tegami.crypto.store.PasswordIncorrectException;
import i2p.tegami.crypto.store.StoreCipher;

/**
 * Everything on the device, encrypted (spec 10): each file is a {@code TGef}
 * file under its own key derived from the master key {@code MK}.
 *
 * <pre>
 * dir/derivparams         Argon2id parameters, not encrypted (10.1); absent without a password
 * dir/state               identities, keys, contacts, poll state ({@link MailState})
 * dir/mail/NAME           received messages
 * dir/pending/NAME        fragments of messages not yet complete
 * </pre>
 *
 * A file is replaced by writing a new one and renaming it over the old one,
 * so no old version is left behind (10.3). Not thread safe.
 */
public final class LocalStore implements AutoCloseable {
    static final String DERIVPARAMS = "derivparams";
    static final String STATE = "state";

    private final Path dir;
    private final MasterKey mk;
    private final SecureRandom random;

    private LocalStore(Path dir, MasterKey mk, SecureRandom random) {
        this.dir = dir;
        this.mk = mk;
        this.random = random;
    }

    /** Creates a store protected by a password (spec 10.1). */
    public static LocalStore create(Path dir, byte[] password, KdfParameters params, SecureRandom random)
            throws IOException {
        Files.createDirectories(dir);
        if (Files.exists(dir.resolve(STATE)) || Files.exists(dir.resolve(DERIVPARAMS))) {
            throw new IOException("a store already exists in " + dir);
        }
        Files.write(dir.resolve(DERIVPARAMS), params.encode());
        LocalStore s = new LocalStore(dir, MasterKey.derive(password, params), random);
        s.write(STATE, new MailState().encode());
        return s;
    }

    /** Opens a store protected by a password. */
    public static LocalStore open(Path dir, byte[] password, SecureRandom random)
            throws IOException, PasswordIncorrectException {
        KdfParameters params = KdfParameters.decode(Files.readAllBytes(dir.resolve(DERIVPARAMS)));
        LocalStore s = new LocalStore(dir, MasterKey.derive(password, params), random);
        try {
            s.read(STATE);
        } catch (DecryptionException e) {
            s.close();
            throw new PasswordIncorrectException();
        }
        return s;
    }

    /**
     * Creates or opens a store with a master key kept elsewhere, such as the
     * Android Keystore (spec 10.1, no password).
     */
    public static LocalStore withKey(Path dir, MasterKey mk, SecureRandom random) throws IOException {
        Files.createDirectories(dir);
        LocalStore s = new LocalStore(dir, mk, random);
        if (!Files.exists(dir.resolve(STATE))) {
            s.write(STATE, new MailState().encode());
        }
        return s;
    }

    /** Reads and decrypts a file. */
    public byte[] read(String name) throws IOException, DecryptionException {
        return StoreCipher.decrypt(mk, Files.readAllBytes(path(name)));
    }

    public boolean exists(String name) {
        return Files.exists(path(name));
    }

    /** Encrypts and writes a file, replacing any old version. */
    public void write(String name, byte[] plaintext) throws IOException {
        Path f = path(name);
        Files.createDirectories(f.getParent());
        Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
        Files.write(tmp, StoreCipher.encrypt(mk, plaintext, random));
        Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * A copy of the master key, to seal it under another secret (an
     * application password of the plugin). The caller zeroizes it.
     */
    public byte[] masterKeyBytes() {
        return mk.bytes();
    }

    /** When the file was last written, in milliseconds since 1970. */
    public long modified(String name) throws IOException {
        return Files.getLastModifiedTime(path(name)).toMillis();
    }

    public void delete(String name) throws IOException {
        Files.deleteIfExists(path(name));
    }

    /** Names of the files in a subdirectory ({@code "mail"}, {@code "pending"}), sorted. */
    public List<String> list(String subdir) throws IOException {
        Path d = dir.resolve(subdir);
        List<String> out = new ArrayList<>();
        if (!Files.isDirectory(d)) {
            return out;
        }
        try (Stream<Path> s = Files.list(d)) {
            s.map(p -> p.getFileName().toString()).filter(n -> !n.endsWith(".tmp")).sorted()
                    .forEach(n -> out.add(subdir + "/" + n));
        }
        return out;
    }

    private Path path(String name) {
        if (name.contains("..") || name.startsWith("/")) {
            throw new IllegalArgumentException("bad file name: " + name);
        }
        return dir.resolve(name);
    }

    /** Erases the master key from memory. */
    @Override
    public void close() {
        mk.destroy();
    }
}
