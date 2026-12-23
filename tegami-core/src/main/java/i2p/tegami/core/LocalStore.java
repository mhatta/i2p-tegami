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
import java.io.InputStream;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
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
 * dir/files/HEX           every other file, under a name that says nothing (10.2)
 * </pre>
 *
 * Inside the program files have names such as {@code mail/OWNER_MSID}. On
 * the disk they are {@code HMAC(name)}, all in one directory, so that
 * without the password one sees how many files there are, their sizes and
 * times, but not whose mail it is or which files are mail. The names are
 * read from the files' headers when they are first asked for.
 *
 * <p>A file is replaced by writing a new one and renaming it over the old
 * one, so no old version is left behind (10.3). A store of version 1, with
 * the names in the clear, is converted when it is opened.
 */
public final class LocalStore implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(LocalStore.class.getName());
    static final String DERIVPARAMS = "derivparams";
    static final String STATE = "state";
    static final String FILES = "files";

    private final Path dir;
    private final MasterKey mk;
    private final SecureRandom random;
    /** The names of the files but the state; {@code null} until asked for. */
    private TreeSet<String> names;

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
            s.checkAndConvert();
        } catch (DecryptionException e) {
            s.close();
            throw new PasswordIncorrectException();
        } catch (IOException | RuntimeException e) {
            s.close();
            throw e;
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
            return s;
        }
        try {
            s.checkAndConvert();
        } catch (DecryptionException e) {
            s.close();
            throw new IOException("the key does not open the store in " + dir, e);
        }
        return s;
    }

    // ---- version 1

    /** Makes sure that the key opens the state, and converts a store of version 1. */
    private void checkAndConvert() throws IOException, DecryptionException {
        byte[] state = Files.readAllBytes(dir.resolve(STATE));
        if (!StoreCipher.isV1(state)) {
            StoreCipher.decrypt(mk, STATE, state);
            return;
        }
        byte[] plain = StoreCipher.decryptV1(mk, state);
        // the state goes last: while it is of version 1, an interrupted conversion is taken up again
        convert(dir, "");
        for (String sub : List.of("mail", "pending", "sent")) {
            Path d = dir.resolve(sub);
            if (Files.isDirectory(d)) {
                convert(d, sub + "/");
                try {
                    Files.deleteIfExists(d);
                } catch (DirectoryNotEmptyException e) {
                    LOG.log(Level.WARNING, "files that could not be converted are left in " + d);
                }
            }
        }
        write(STATE, plain);
        LOG.log(Level.INFO, "the mail store was converted to version 2");
    }

    private void convert(Path from, String prefix) throws IOException {
        List<Path> all;
        try (Stream<Path> s = Files.list(from)) {
            all = s.filter(Files::isRegularFile).collect(Collectors.toList());
        }
        for (Path f : all) {
            String name = prefix + f.getFileName();
            if (name.equals(STATE)) {
                continue;
            }
            if (name.endsWith(".tmp") && !prefix.isEmpty()) {
                Files.delete(f); // a write that was interrupted
                continue;
            }
            byte[] old = Files.readAllBytes(f);
            if (!StoreCipher.isV1(old)) {
                continue; // derivparams, or not ours
            }
            byte[] plain;
            try {
                plain = StoreCipher.decryptV1(mk, old);
            } catch (DecryptionException e) {
                LOG.log(Level.WARNING, "cannot read " + f + "; it is left as it is", e);
                continue;
            }
            FileTime time = Files.getLastModifiedTime(f);
            write(name, plain);
            Files.setLastModifiedTime(path(name), time); // incomplete mail is dropped by its age
            Files.delete(f);
        }
    }

    // ---- files

    /** Reads and decrypts a file. */
    public synchronized byte[] read(String name) throws IOException, DecryptionException {
        return StoreCipher.decrypt(mk, name, Files.readAllBytes(path(name)));
    }

    public synchronized boolean exists(String name) {
        return Files.exists(path(name));
    }

    /** Encrypts and writes a file, replacing any old version. */
    public synchronized void write(String name, byte[] plaintext) throws IOException {
        Path f = path(name);
        Files.createDirectories(f.getParent());
        Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
        Files.write(tmp, StoreCipher.encrypt(mk, name, plaintext, random));
        Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        if (names != null && !name.equals(STATE)) {
            names.add(name);
        }
    }

    /**
     * A copy of the master key, to seal it under another secret (an
     * application password of the plugin). The caller zeroizes it.
     */
    public byte[] masterKeyBytes() {
        return mk.bytes();
    }

    /** When the file was last written, in milliseconds since 1970. */
    public synchronized long modified(String name) throws IOException {
        return Files.getLastModifiedTime(path(name)).toMillis();
    }

    public synchronized void delete(String name) throws IOException {
        Files.deleteIfExists(path(name));
        if (names != null) {
            names.remove(name);
        }
    }

    /** Names of the files whose name starts with {@code subdir/} (such as {@code "mail"}), sorted. */
    public synchronized List<String> list(String subdir) throws IOException {
        if (names == null) {
            names = readNames();
        }
        // '0' comes right after '/'
        return new ArrayList<>(names.subSet(subdir + "/", subdir + "0"));
    }

    private TreeSet<String> readNames() throws IOException {
        TreeSet<String> out = new TreeSet<>();
        Path d = dir.resolve(FILES);
        if (!Files.isDirectory(d)) {
            return out;
        }
        List<Path> all;
        try (Stream<Path> s = Files.list(d)) {
            all = s.collect(Collectors.toList());
        }
        for (Path f : all) {
            String n = f.getFileName().toString();
            if (n.endsWith(".tmp")) {
                Files.deleteIfExists(f); // a write that was interrupted
                continue;
            }
            try (InputStream in = Files.newInputStream(f)) {
                out.add(StoreCipher.name(mk, n, header(in)));
            } catch (DecryptionException e) {
                LOG.log(Level.WARNING, "ignoring " + f + ": " + e.getMessage());
            }
        }
        return out;
    }

    private Path path(String name) {
        return name.equals(STATE) ? dir.resolve(STATE) : dir.resolve(FILES).resolve(StoreCipher.diskName(mk, name));
    }

    /** Erases the master key from memory. */
    @Override
    public synchronized void close() {
        mk.destroy();
        names = null;
    }

    /** The first bytes of a store file; fewer if it is shorter. */
    private static byte[] header(InputStream in) throws IOException {
        byte[] h = new byte[StoreCipher.HEADER_SIZE];
        int n = 0;
        for (int r; n < h.length && (r = in.read(h, n, h.length - n)) > 0; ) {
            n += r;
        }
        return Arrays.copyOf(h, n);
    }
}
