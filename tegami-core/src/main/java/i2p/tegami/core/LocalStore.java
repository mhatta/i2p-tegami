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
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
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
import i2p.tegami.crypto.PrivateFile;
import i2p.tegami.crypto.store.BackupException;
import i2p.tegami.crypto.store.KdfParameters;
import i2p.tegami.crypto.store.MasterKey;
import i2p.tegami.crypto.store.PasswordIncorrectException;
import i2p.tegami.crypto.store.StoreCipher;
import i2p.tegami.protocol.MalformedPacketException;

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
 *
 * <p>{@link #changePassword} and {@link #changeKey} write the whole store
 * anew beside the old one ({@code dir.new}) and then put it in its place, the
 * old one being {@code dir.old} for a moment; {@link #recover} finishes that
 * if it was interrupted.
 */
public final class LocalStore implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(LocalStore.class.getName());
    static final String DERIVPARAMS = "derivparams";
    static final String STATE = "state";
    static final String FILES = "files";

    /** Not final only for {@link #restore}. */
    private Path dir;
    private MasterKey mk;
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

    // ---- another password or key

    /**
     * Protects the store with this password from now on. Every file is
     * encrypted anew, so that neither the old password nor the old key opens
     * anything written from now on; a copy of the store made earlier stays as
     * it was. What is in the directory beside the store's own files, such as
     * the old key sealed under application passwords, goes with the old store.
     *
     * <p>If this throws, the store is still the old one.
     */
    public synchronized void changePassword(byte[] password, KdfParameters params) throws IOException {
        changeTo(MasterKey.derive(password, params), params);
    }

    /** As {@link #changePassword}, to a master key kept elsewhere (see {@link #withKey}). */
    public synchronized void changeKey(MasterKey key) throws IOException {
        changeTo(key, null);
    }

    private void changeTo(MasterKey key, KdfParameters params) throws IOException {
        Path to = beside(dir, ".new");
        Path old = beside(dir, ".old");
        LocalStore s = new LocalStore(to, key, random);
        boolean swapped = false;
        try {
            deleteTree(to);
            deleteTree(old);
            Files.createDirectories(to.resolve(FILES));
            PrivateFile.restrict(to);
            if (params != null) {
                writeThrough(to.resolve(DERIVPARAMS), params.encode());
            }
            for (String name : allNames()) {
                byte[] plain;
                try {
                    plain = read(name);
                } catch (DecryptionException e) {
                    LOG.log(Level.WARNING, "a damaged file is left out", e);
                    continue;
                }
                Path f = s.path(name);
                writeThrough(f, StoreCipher.encrypt(key, name, plain, random));
                Arrays.fill(plain, (byte) 0);
                Files.setLastModifiedTime(f, Files.getLastModifiedTime(path(name))); // incomplete mail is dropped by its age
            }
            byte[] state = read(STATE);
            writeThrough(to.resolve(STATE), StoreCipher.encrypt(key, STATE, state, random));
            Arrays.fill(state, (byte) 0);
            StoreCipher.decrypt(key, STATE, Files.readAllBytes(to.resolve(STATE)));
            sync(to.resolve(FILES));
            sync(to);
            swap(to, dir, old);
            swapped = true;
        } catch (DecryptionException e) {
            throw new IOException("the state of the store cannot be read", e);
        } finally {
            if (!swapped) {
                key.destroy();
                tryDelete(to);
            }
        }
        mk.destroy();
        mk = key;
        sync(dir.toAbsolutePath().getParent());
        tryDelete(old);
    }

    /** Puts {@code to} in the place of {@code dir}, which becomes {@code old} if it is there. */
    private static void swap(Path to, Path dir, Path old) throws IOException {
        boolean there = Files.exists(dir);
        if (there) {
            Files.move(dir, old, StandardCopyOption.ATOMIC_MOVE);
        }
        try {
            Files.move(to, dir, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            if (there) {
                Files.move(old, dir, StandardCopyOption.ATOMIC_MOVE);
            }
            throw e;
        }
    }

    // ---- backups

    /** Writes everything that is in the store to a backup; nothing changes in it meanwhile. */
    public synchronized void backUp(Backup.Writer to) throws IOException {
        try {
            add(to, STATE);
        } catch (DecryptionException e) {
            throw new IOException("the state of the store cannot be read", e);
        }
        for (String name : allNames()) {
            try {
                add(to, name);
            } catch (DecryptionException e) {
                LOG.log(Level.WARNING, "a damaged file is left out", e);
            }
        }
    }

    private void add(Backup.Writer to, String name) throws IOException, DecryptionException {
        byte[] plain = read(name);
        to.add(new Backup.Entry(name, modified(name), plain));
        Arrays.fill(plain, (byte) 0);
    }

    /**
     * Makes a store out of a backup, protected by this password. It is written
     * beside {@code dir}, where there must be none, and can be changed there; it is
     * in its place only after {@link #install}. If this throws, or that is never
     * called, there is no store, and {@link #recover} removes what is left.
     *
     * @throws BackupException if the backup is damaged, or a newer version made it
     */
    public static LocalStore restore(Path dir, Backup.Reader from, byte[] password, KdfParameters params,
            SecureRandom random) throws IOException {
        Path to = beside(dir, ".new");
        deleteTree(to);
        Files.createDirectories(to.resolve(FILES));
        PrivateFile.restrict(to);
        writeThrough(to.resolve(DERIVPARAMS), params.encode());
        LocalStore s = new LocalStore(to, MasterKey.derive(password, params), random);
        boolean done = false;
        try {
            for (Backup.Entry e = from.next(); e != null; e = from.next()) {
                if (e.name().equals(STATE)) {
                    try {
                        MailState.decode(e.data(), random);
                    } catch (MalformedPacketException x) {
                        throw new BackupException("the state in the backup cannot be read: " + x.getMessage(),
                                MailState.isNewer(e.data()));
                    }
                } else if (!Files.exists(to.resolve(STATE))) {
                    throw new BackupException("the backup is damaged: no state");
                }
                Path f = s.path(e.name());
                if (Files.exists(f)) {
                    throw new BackupException("the backup is damaged: a file is in it twice");
                }
                writeThrough(f, StoreCipher.encrypt(s.mk, e.name(), e.data(), random));
                Arrays.fill(e.data(), (byte) 0);
                Files.setLastModifiedTime(f, FileTime.fromMillis(e.time())); // incomplete mail is dropped by its age
            }
            if (!Files.exists(to.resolve(STATE))) {
                throw new BackupException("the backup is damaged: no state");
            }
            done = true;
            return s;
        } finally {
            if (!done) {
                s.discard();
            }
        }
    }

    /** Puts a store that was made by {@link #restore} in its place. */
    public synchronized void install(Path place) throws IOException {
        if (Files.exists(place.resolve(STATE)) || Files.exists(place.resolve(DERIVPARAMS))) {
            throw new IOException("a store already exists in " + place);
        }
        Path old = beside(place, ".old");
        deleteTree(old);
        sync(dir.resolve(FILES));
        sync(dir);
        swap(dir, place, old);
        dir = place;
        sync(place.toAbsolutePath().getParent());
        tryDelete(old);
    }

    /** Closes a store that was made by {@link #restore} and not installed, and deletes it. */
    public synchronized void discard() {
        close();
        tryDelete(dir);
    }

    /**
     * Finishes what an interrupted change of the password or key left behind:
     * the new store takes its place if it was complete, and is deleted
     * otherwise. To be called before the store is looked for; does nothing if
     * there is nothing to do.
     */
    public static void recover(Path dir) throws IOException {
        Path to = beside(dir, ".new");
        Path old = beside(dir, ".old");
        // the old store is moved away only once the new one is complete
        if (Files.exists(old) && !Files.exists(dir)) {
            Files.move(Files.exists(to) ? to : old, dir, StandardCopyOption.ATOMIC_MOVE);
        }
        deleteTree(to);
        deleteTree(old);
    }

    private static Path beside(Path dir, String suffix) {
        return dir.resolveSibling(dir.getFileName() + suffix);
    }

    private static void writeThrough(Path f, byte[] data) throws IOException {
        try (FileChannel c = FileChannel.open(f, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ByteBuffer b = ByteBuffer.wrap(data);
            while (b.hasRemaining()) {
                c.write(b);
            }
            c.force(true);
        }
    }

    /** Writes the entries of a directory to the disk, where the system can do that. */
    private static void sync(Path d) {
        try (FileChannel c = FileChannel.open(d, StandardOpenOption.READ)) {
            c.force(true);
        } catch (IOException e) {
            LOG.log(Level.FINE, "cannot sync " + d, e); // Windows opens no directories
        }
    }

    private static void tryDelete(Path d) {
        try {
            deleteTree(d);
        } catch (IOException e) {
            LOG.log(Level.WARNING, "cannot delete " + d + "; that is tried again at the next start", e);
        }
    }

    private static void deleteTree(Path d) throws IOException {
        if (!Files.exists(d)) {
            return;
        }
        List<Path> all;
        try (Stream<Path> s = Files.walk(d)) {
            all = s.collect(Collectors.toList());
        }
        for (int i = all.size() - 1; i >= 0; i--) {
            Files.delete(all.get(i));
        }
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
    public synchronized byte[] masterKeyBytes() {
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
        // '0' comes right after '/'
        return new ArrayList<>(allNames().subSet(subdir + "/", subdir + "0"));
    }

    /** The names of all files but the state. */
    private TreeSet<String> allNames() throws IOException {
        if (names == null) {
            names = readNames();
        }
        return names;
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
