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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.crypto.XWing;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.data.NodeRecord;

/**
 * A node's keys for relaying (spec 6.2): the ML-DSA-65 half of its node key,
 * which stays, and the X-Wing keys that relays open layers with, made anew
 * every {@link #LIFETIME_MILLIS}. A key stays usable until
 * {@link #GRACE_MILLIS} after its record expires, for packets built with
 * the old record; then it is erased. The file is written as the node key
 * is: readable by its owner only, not encrypted, since a node relays while
 * the mail store is locked.
 */
public final class RelayKeys {
    /** {@code NODE_KEY_LIFETIME}: 30 days. */
    public static final long LIFETIME_MILLIS = 30L * 86_400_000L;
    /** A new key is made this long before the current record expires. */
    static final long RENEW_BEFORE_MILLIS = 86_400_000L;
    /** An expired key is kept this long (spec 6.2: 7 days). */
    public static final long GRACE_MILLIS = 7L * 86_400_000L;
    private static final byte[] MAGIC = {'T', 'G', 'r', 'k', 1};

    private record Kem(long from, long until, byte[] seed) {
    }

    private final Path file;
    private final I2PDestination destination;
    private final byte[] destinationSeed;
    private final byte[] mldsaSeed;
    private final List<Kem> kems = new ArrayList<>();
    private final SecureRandom random;
    private NodeRecord record;

    private RelayKeys(Path file, I2PDestination destination, byte[] destinationSeed, byte[] mldsaSeed,
            SecureRandom random) {
        this.file = file;
        this.destination = destination;
        this.destinationSeed = destinationSeed.clone();
        this.mldsaSeed = mldsaSeed;
        this.random = random;
    }

    /**
     * Loads the keys from {@code file}, or makes them; {@code file} may be
     * {@code null} to keep them in memory only (tests).
     */
    public static RelayKeys load(Path file, I2PDestination destination, byte[] destinationSeed, SecureRandom random)
            throws IOException {
        if (file != null && Files.exists(file)) {
            ByteBuffer b = ByteBuffer.wrap(Files.readAllBytes(file));
            byte[] magic = new byte[MAGIC.length];
            b.get(magic);
            if (!Arrays.equals(magic, MAGIC)) {
                throw new IOException(file + " is not a relay key file");
            }
            byte[] ml = new byte[32];
            b.get(ml);
            RelayKeys k = new RelayKeys(file, destination, destinationSeed, ml, random);
            int n = b.getInt();
            for (int i = 0; i < n; i++) {
                long from = b.getLong();
                long until = b.getLong();
                byte[] seed = new byte[XWing.SEED_SIZE];
                b.get(seed);
                k.kems.add(new Kem(from, until, seed));
            }
            return k;
        }
        byte[] ml = new byte[32];
        random.nextBytes(ml);
        RelayKeys k = new RelayKeys(file, destination, destinationSeed, ml, random);
        k.save();
        return k;
    }

    /** This node's record, signed, valid now; makes a new relay key when the current one is near its end. */
    public synchronized NodeRecord record(long now) {
        Kem cur = kems.isEmpty() ? null : kems.get(kems.size() - 1);
        if (cur == null || now >= cur.until() - RENEW_BEFORE_MILLIS || now < cur.from()) {
            byte[] seed = new byte[XWing.SEED_SIZE];
            random.nextBytes(seed);
            cur = new Kem(now, now + LIFETIME_MILLIS, seed);
            kems.add(cur);
            kems.removeIf(k -> k.until() + GRACE_MILLIS <= now);
            record = null;
            try {
                save();
            } catch (IOException e) {
                throw new IllegalStateException("cannot save the relay keys", e);
            }
        }
        if (record == null || record.until() != cur.until()) {
            CompositeSignature.PrivateKey key = CompositeSignature.PrivateKey.fromSeeds(destinationSeed, mldsaSeed);
            record = NodeRecord.create(destination, key, XWing.publicKey(cur.seed()), Protocol.VERSION, cur.from(),
                    cur.until(), random);
        }
        return record;
    }

    /** The X-Wing seeds a layer may have been sealed for: the newest first. */
    public synchronized List<byte[]> openingSeeds(long now) {
        List<byte[]> out = new ArrayList<>();
        for (int i = kems.size() - 1; i >= 0; i--) {
            Kem k = kems.get(i);
            if (k.until() + GRACE_MILLIS > now) {
                out.add(k.seed().clone());
            }
        }
        return out;
    }

    private void save() throws IOException {
        if (file == null) {
            return;
        }
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes(MAGIC);
        o.writeBytes(mldsaSeed);
        ByteBuffer n = ByteBuffer.allocate(4).putInt(kems.size());
        o.writeBytes(n.array());
        for (Kem k : kems) {
            o.writeBytes(ByteBuffer.allocate(16).putLong(k.from()).putLong(k.until()).array());
            o.writeBytes(k.seed());
        }
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(tmp, o.toByteArray());
        if (Files.getFileStore(tmp).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(tmp, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
