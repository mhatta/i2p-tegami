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

package i2p.tegami.dht;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.ProofOfWork;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.data.DeletionInfo;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.Succession;

/**
 * A {@link PacketStore} on disk: one file per packet, as in Bote
 * (implementation plan, section 3). The contents are already encrypted, so no
 * database is used.
 *
 * <pre>
 * root/email/ab/abcd...   Email packet (E), as received plus TIME
 * root/index/ab/abcd...   all entries of one mailbox, as an I packet
 * root/bundle/ab/abcd...  key bundle (B)
 * root/deleted/ab/abcd... deletion record, as a T packet with one entry
 * </pre>
 *
 * The file name is the hex DHT key; the subdirectory is its first byte.
 * Writes go to a temporary file that is then renamed over the old one. Index
 * entries and deletion records are kept in memory; Email packets and bundles
 * are read from disk when asked for, with their metadata in memory. A file
 * that cannot be read at start-up is skipped and reported.
 */
public final class FilePacketStore implements PacketStore {
    private static final Logger LOG = Logger.getLogger(FilePacketStore.class.getName());

    private final Path emailDir;
    private final Path indexDir;
    private final Path bundleDir;
    private final Path successionDir;
    private final Path deletedDir;
    private final ProtocolParams params;
    private final Map<Bytes32, EmailMeta> emails = new HashMap<>();
    private final Map<Bytes32, List<IndexPacket.Entry>> index = new HashMap<>();
    private final Map<Bytes32, BundleMeta> bundles = new HashMap<>();
    private final Map<Bytes32, SuccessionMeta> successions = new HashMap<>();
    private final Map<Bytes32, DeletionInfo.Entry> deletions = new HashMap<>();
    private int skipped;

    private FilePacketStore(Path root, ProtocolParams params) {
        this.emailDir = root.resolve("email");
        this.indexDir = root.resolve("index");
        this.bundleDir = root.resolve("bundle");
        this.successionDir = root.resolve("certificate");
        this.deletedDir = root.resolve("deleted");
        this.params = params;
    }

    /** Opens (and creates if needed) a store under {@code root}, reading what is there. */
    public static FilePacketStore open(Path root, ProtocolParams params) throws IOException {
        FilePacketStore s = new FilePacketStore(root, params);
        for (Path d : List.of(s.emailDir, s.indexDir, s.bundleDir, s.successionDir, s.deletedDir)) {
            Files.createDirectories(d);
        }
        s.load();
        return s;
    }

    /** Files that could not be read at start-up. */
    public int skipped() {
        return skipped;
    }

    private void load() throws IOException {
        for (Path f : files(emailDir)) {
            EmailPacket p = read(f, b -> EmailPacket.decode(b, params));
            if (p != null) {
                emails.put(p.key(), new EmailMeta(p.time(), p.dv()));
            }
        }
        for (Path f : files(indexDir)) {
            IndexPacket p = read(f, IndexPacket::decode);
            if (p != null) {
                index.put(p.mailbox(), p.entries());
            }
        }
        for (Path f : files(bundleDir)) {
            KeyBundle b = read(f, KeyBundle::decode);
            if (b != null) {
                bundles.put(b.bkey(), new BundleMeta(b.from(), b.until()));
            }
        }
        for (Path f : files(successionDir)) {
            Stored s = read(f, FilePacketStore::stored);
            if (s != null) {
                successions.put(keyOf(s), s.meta());
            }
        }
        for (Path f : files(deletedDir)) {
            DeletionInfo t = read(f, DeletionInfo::decode);
            if (t != null && t.entries().size() == 1) {
                deletions.put(t.entries().get(0).key(), t.entries().get(0));
            }
        }
    }

    /** A certificate as it is on disk: after the time when it was last stored (u64) and its proof of work. */
    private record Stored(Succession s, ProofOfWork work, long time) {
        SuccessionMeta meta() {
            return new SuccessionMeta(s.hash(), s.since(), work, time);
        }
    }

    private static Stored stored(byte[] data) throws MalformedPacketException {
        ByteReader r = new ByteReader(data);
        long time = r.u64("time");
        ProofOfWork work = ProofOfWork.read(r);
        return new Stored(Succession.decode(r.rest()), work, time);
    }

    private interface Decoder<T> {
        T decode(byte[] data) throws MalformedPacketException;
    }

    private <T> T read(Path f, Decoder<T> d) {
        try {
            T t = d.decode(Files.readAllBytes(f));
            if (!f.getFileName().toString().equals(keyOf(t).toHex())) {
                throw new MalformedPacketException("file name does not match the key");
            }
            return t;
        } catch (MalformedPacketException e) {
            // damaged, or of an older version of the protocol: of no use to anyone
            skipped++;
            LOG.log(Level.INFO, "removing unreadable DHT file " + f + ": " + e.getMessage());
            try {
                Files.deleteIfExists(f);
            } catch (IOException x) {
                LOG.log(Level.WARNING, "cannot remove " + f + ": " + x.getMessage());
            }
            return null;
        } catch (IOException e) {
            skipped++;
            LOG.log(Level.WARNING, "skipping unreadable DHT file " + f + ": " + e.getMessage());
            return null;
        }
    }

    private static Bytes32 keyOf(Object o) {
        if (o instanceof EmailPacket e) {
            return e.key();
        }
        if (o instanceof IndexPacket i) {
            return i.mailbox();
        }
        if (o instanceof KeyBundle b) {
            return b.bkey();
        }
        if (o instanceof Stored s) {
            return KeyBundle.bkey(s.s().address().hash());
        }
        return ((DeletionInfo) o).entries().get(0).key();
    }

    private static List<Path> files(Path dir) throws IOException {
        List<Path> out = new ArrayList<>();
        try (Stream<Path> s = Files.walk(dir, 2)) {
            s.filter(Files::isRegularFile).filter(p -> !p.getFileName().toString().endsWith(".tmp"))
                    .forEach(out::add);
        }
        return out;
    }

    private static Path path(Path dir, Bytes32 key) {
        String hex = key.toHex();
        return dir.resolve(hex.substring(0, 2)).resolve(hex);
    }

    private static void write(Path dir, Bytes32 key, byte[] data) {
        Path f = path(dir, key);
        try {
            Files.createDirectories(f.getParent());
            Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
            Files.write(tmp, data);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void delete(Path dir, Bytes32 key) {
        try {
            Files.deleteIfExists(path(dir, key));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static byte[] readFile(Path dir, Bytes32 key) {
        try {
            return Files.readAllBytes(path(dir, key));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public EmailPacket email(Bytes32 key) {
        if (!emails.containsKey(key)) {
            return null;
        }
        try {
            return EmailPacket.decode(readFile(emailDir, key), params);
        } catch (MalformedPacketException e) {
            throw new UncheckedIOException(new IOException("corrupt DHT file for " + key, e));
        }
    }

    @Override
    public EmailMeta emailMeta(Bytes32 key) {
        return emails.get(key);
    }

    @Override
    public void putEmail(EmailPacket packet) {
        write(emailDir, packet.key(), packet.encode());
        emails.put(packet.key(), new EmailMeta(packet.time(), packet.dv()));
    }

    @Override
    public void removeEmail(Bytes32 key) {
        delete(emailDir, key);
        emails.remove(key);
    }

    @Override
    public List<Bytes32> emailKeys() {
        return new ArrayList<>(emails.keySet());
    }

    @Override
    public List<IndexPacket.Entry> index(Bytes32 mailbox) {
        List<IndexPacket.Entry> l = index.get(mailbox);
        return l == null ? List.of() : l;
    }

    @Override
    public void putIndex(Bytes32 mailbox, List<IndexPacket.Entry> entries) {
        if (entries.isEmpty()) {
            delete(indexDir, mailbox);
            index.remove(mailbox);
            return;
        }
        IndexPacket p = new IndexPacket(mailbox, entries);
        write(indexDir, mailbox, p.encode());
        index.put(mailbox, p.entries());
    }

    @Override
    public List<Bytes32> mailboxes() {
        return new ArrayList<>(index.keySet());
    }

    @Override
    public KeyBundle bundle(Bytes32 bkey) {
        if (!bundles.containsKey(bkey)) {
            return null;
        }
        try {
            return KeyBundle.decode(readFile(bundleDir, bkey));
        } catch (MalformedPacketException e) {
            throw new UncheckedIOException(new IOException("corrupt DHT file for " + bkey, e));
        }
    }

    @Override
    public BundleMeta bundleMeta(Bytes32 bkey) {
        return bundles.get(bkey);
    }

    @Override
    public void putBundle(KeyBundle bundle) {
        write(bundleDir, bundle.bkey(), bundle.encode());
        bundles.put(bundle.bkey(), new BundleMeta(bundle.from(), bundle.until()));
    }

    @Override
    public void removeBundle(Bytes32 bkey) {
        delete(bundleDir, bkey);
        bundles.remove(bkey);
    }

    @Override
    public List<Bytes32> bundleKeys() {
        return new ArrayList<>(bundles.keySet());
    }

    @Override
    public Succession succession(Bytes32 bkey) {
        if (!successions.containsKey(bkey)) {
            return null;
        }
        try {
            return stored(readFile(successionDir, bkey)).s();
        } catch (MalformedPacketException e) {
            throw new UncheckedIOException(new IOException("corrupt DHT file for " + bkey, e));
        }
    }

    @Override
    public SuccessionMeta successionMeta(Bytes32 bkey) {
        return successions.get(bkey);
    }

    @Override
    public void putSuccession(Bytes32 bkey, Succession s, ProofOfWork work, long stored) {
        write(successionDir, bkey, new ByteWriter(8 + ProofOfWork.SIZE + Succession.SIZE).u64(stored)
                .bytes(work.encode()).bytes(s.encode()).toByteArray());
        successions.put(bkey, new SuccessionMeta(s.hash(), s.since(), work, stored));
    }

    @Override
    public void removeSuccession(Bytes32 bkey) {
        delete(successionDir, bkey);
        successions.remove(bkey);
    }

    @Override
    public List<Bytes32> successionKeys() {
        return new ArrayList<>(successions.keySet());
    }

    @Override
    public DeletionInfo.Entry deletion(Bytes32 key) {
        return deletions.get(key);
    }

    @Override
    public void putDeletion(DeletionInfo.Entry entry) {
        write(deletedDir, entry.key(), new DeletionInfo(List.of(entry)).encode());
        deletions.put(entry.key(), entry);
    }

    @Override
    public void removeDeletion(Bytes32 key) {
        delete(deletedDir, key);
        deletions.remove(key);
    }

    @Override
    public List<Bytes32> deletionKeys() {
        return new ArrayList<>(deletions.keySet());
    }
}
