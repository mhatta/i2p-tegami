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

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.data.NodeRecord;

/**
 * Which ML-DSA key belongs to which node (spec 4.2). A node record names that
 * key itself, and only the Ed25519 half of its signature ties it to the I2P
 * destination: whoever can forge Ed25519 could put a key of their own there.
 * So the key of a built-in node is compared with the list that comes with the
 * program, and that of any other with the first one it was seen with, also
 * after its record has expired. What this cannot see is a forgery at first
 * sight, of a node that no list has.
 */
final class NodeKeyPins {
    private static final Logger LOG = Logger.getLogger(NodeKeyPins.class.getName());
    private static final byte[] MAGIC = {'T', 'G', 'p', 'n', 1};
    /** The most nodes remembered; those not seen for longest are forgotten first. */
    static final int MAX_KEPT = 5_000;
    /** The time a node was seen is written again only when it is this much later. */
    private static final long SEEN_AGAIN_MILLIS = 86_400_000L;

    private record Pin(Bytes32 key, long seen) {
    }

    private final Path file;
    /** By node ID. */
    private final Map<Bytes32, Pin> learnt = new HashMap<>();
    private Map<Bytes32, Bytes32> builtin = Map.of();
    /** Nodes a warning was given for, so that the log does not fill. */
    private final Set<Bytes32> warned = new HashSet<>();
    private boolean changed;

    /** @param file where the keys seen are kept, or {@code null} for memory only */
    NodeKeyPins(Path file) {
        this.file = file;
        load();
    }

    /** Sets the keys that are known beforehand, by node ID; they count more than what was seen. */
    synchronized void setBuiltin(Map<Bytes32, Bytes32> keys) {
        builtin = Map.copyOf(keys);
    }

    /**
     * Whether a record, whose signature has been checked, carries the key its
     * node is known by; remembers the key of a node that is new.
     */
    synchronized boolean accept(NodeRecord r, long now) {
        Bytes32 id = r.nodeId();
        Bytes32 key = r.relaySigningKeyHash();
        Bytes32 fixed = builtin.get(id);
        Pin pin = learnt.get(id);
        Bytes32 expected = fixed != null ? fixed : pin != null ? pin.key() : key;
        if (!expected.equals(key)) {
            if (warned.add(id)) {
                LOG.log(Level.WARNING, "the relay " + r.destination().b32() + " has another ML-DSA key than "
                        + (fixed != null ? "the list of built-in nodes says" : "before")
                        + ". It is not used: either its relay.keys were lost, or somebody poses as it");
            }
            return false;
        }
        warned.remove(id);
        if (pin == null || !pin.key().equals(key) || now - pin.seen() >= SEEN_AGAIN_MILLIS) {
            learnt.put(id, new Pin(key, now));
            changed = true;
            forgetOldest();
        }
        return true;
    }

    private void forgetOldest() {
        while (learnt.size() > MAX_KEPT) {
            learnt.remove(java.util.Collections.min(learnt.entrySet(),
                    Comparator.comparingLong(e -> e.getValue().seen())).getKey());
        }
    }

    synchronized int size() {
        return learnt.size();
    }

    private void load() {
        if (file == null || !Files.exists(file)) {
            return;
        }
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            byte[] magic = new byte[MAGIC.length];
            in.readFully(magic);
            if (!Arrays.equals(magic, MAGIC)) {
                throw new IOException("not a file of node keys");
            }
            int n = in.readUnsignedShort();
            for (int i = 0; i < n; i++) {
                byte[] id = new byte[Bytes32.SIZE];
                byte[] key = new byte[Bytes32.SIZE];
                in.readFully(id);
                in.readFully(key);
                learnt.put(Bytes32.of(id), new Pin(Bytes32.of(key), in.readLong()));
            }
        } catch (IOException e) {
            LOG.log(Level.WARNING, "cannot read all of " + file + "; the keys of relays that are missing are learnt anew: "
                    + e.getMessage());
        }
    }

    /** Writes the keys, if there is something new. */
    synchronized void save() {
        if (file == null || !changed) {
            return;
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            List<Map.Entry<Bytes32, Pin>> all = new ArrayList<>(learnt.entrySet());
            out.write(MAGIC);
            out.writeShort(all.size());
            for (Map.Entry<Bytes32, Pin> e : all) {
                out.write(e.getKey().bytes());
                out.write(e.getValue().key().bytes());
                out.writeLong(e.getValue().seen());
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(tmp, bytes.toByteArray());
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            changed = false;
        } catch (IOException e) {
            LOG.log(Level.WARNING, "cannot save the keys of relays: " + e.getMessage());
        }
    }
}
