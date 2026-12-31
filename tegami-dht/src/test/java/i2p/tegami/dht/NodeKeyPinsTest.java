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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.protocol.data.NodeRecord;
import i2p.tegami.transport.sim.NetworkConditions;

/**
 * Spec 4.2: a node record is not believed for its Ed25519 signature alone. The
 * forger here has the Ed25519 key of a node's destination, as somebody would who
 * can break it, and answers in its place with an ML-DSA key and relay key of their own.
 */
class NodeKeyPinsTest {
    @TempDir
    Path tmp;

    final SimDht sim = new SimDht(NetworkConditions.PERFECT, 21, DhtConfig.DEFAULT);
    SimDht.Node me;
    SimDht.Node victim;
    RelayKeys genuine;
    RelayKeys forged;

    @BeforeEach
    void network() throws Exception {
        me = sim.add();
        victim = sim.join(List.of(me.destination()));
        genuine = keys(victim);
        forged = keys(victim);
        victim.dht().enableRelaying(genuine);
    }

    private static RelayKeys keys(SimDht.Node n) throws Exception {
        return RelayKeys.load(null, n.destination(), n.transport().signingSeed(), new SecureRandom());
    }

    private Relays relays(String records) {
        return new Relays(me.dht(), Relays.Settings.DEFAULT, new SecureRandom(), tmp.resolve(records),
                tmp.resolve("pins"));
    }

    private NodeRecord record(RelayKeys k) {
        return k.record(sim.scheduler.now());
    }

    @Test
    void theForgedRecordIsValidByItself() throws Exception {
        NodeRecord r = record(forged);
        r.verify(sim.scheduler.now()); // which is why the key has to be compared
        assertEquals(victim.destination(), r.destination());
        assertFalse(r.relaySigningKeyHash().equals(genuine.signingKeyHash()));
    }

    @Test
    void aNodeKeepsTheKeyItWasSeenWith() throws Exception {
        Relays a = relays("records");
        sim.await(a.refresh());
        assertEquals(1, a.known());

        // after a restart, and without the record, as when that has expired
        victim.dht().enableRelaying(forged);
        Relays b = relays("none");
        sim.await(b.refresh());
        assertEquals(0, b.known(), "refused");

        // the true one is taken again, once it answers
        victim.dht().enableRelaying(genuine);
        sim.run(Relays.ASK_AGAIN_MILLIS);
        sim.await(b.refresh());
        assertEquals(1, b.known());
    }

    @Test
    void theListOfBuiltinNodesCountsAtFirstSight() throws Exception {
        victim.dht().enableRelaying(forged);
        Relays a = relays("records");
        a.setKnownKeys(Map.of(victim.destination().nodeId(), genuine.signingKeyHash()));
        sim.await(a.refresh());
        assertEquals(0, a.known());
        victim.dht().enableRelaying(genuine);
        sim.run(Relays.ASK_AGAIN_MILLIS);
        sim.await(a.refresh());
        assertEquals(1, a.known());
    }

    @Test
    void theListCountsMoreThanWhatWasSeen() throws Exception {
        victim.dht().enableRelaying(forged);
        Relays a = relays("records");
        sim.await(a.refresh());
        assertEquals(1, a.known(), "a forgery at first sight is not noticed without the list");
        a.setKnownKeys(Map.of(victim.destination().nodeId(), genuine.signingKeyHash()));
        assertEquals(0, a.known(), "a new version brings the key");
        Relays b = relays("records");
        b.setKnownKeys(Map.of(victim.destination().nodeId(), genuine.signingKeyHash()));
        assertEquals(0, b.known(), "nor from the file");
    }

    @Test
    void whoComesFromAnOlderVersionStartsWithTheRecordsThereAre() throws Exception {
        sim.await(relays("records").refresh());
        Files.delete(tmp.resolve("pins"));
        Relays a = relays("records");
        assertEquals(1, a.known());
        sim.await(a.refresh()); // writes the keys, though it had nobody to ask
        victim.dht().enableRelaying(forged);
        Relays b = relays("none");
        sim.await(b.refresh());
        assertEquals(0, b.known());
    }

    @Test
    void aNewRelayKeyOfTheSameNodeIsTaken() {
        NodeKeyPins p = new NodeKeyPins(null);
        long now = sim.scheduler.now();
        NodeRecord first = genuine.record(now);
        NodeRecord later = genuine.record(now + RelayKeys.LIFETIME_MILLIS);
        assertFalse(java.util.Arrays.equals(first.relayKemPublicKey(), later.relayKemPublicKey()));
        assertTrue(p.accept(first, now));
        assertTrue(p.accept(later, now + RelayKeys.LIFETIME_MILLIS));
        assertFalse(p.accept(forged.record(now + RelayKeys.LIFETIME_MILLIS), now + RelayKeys.LIFETIME_MILLIS));
        assertEquals(1, p.size());
    }

    @Test
    void aDamagedFileIsNoReasonToStop() throws Exception {
        Files.write(tmp.resolve("pins"), new byte[] {'T', 'G', 'p', 'n', 1, 0, 9, 1});
        Relays a = relays("records");
        sim.await(a.refresh());
        assertEquals(1, a.known());
        victim.dht().enableRelaying(forged);
        Relays b = relays("none");
        sim.await(b.refresh());
        assertEquals(0, b.known(), "it was written anew");
    }
}
