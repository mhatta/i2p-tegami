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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.SecureRandom;
import java.util.List;

import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.comm.RetrieveRequest;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.Succession;
import i2p.tegami.transport.Reply;
import i2p.tegami.transport.sim.NetworkConditions;

/** Whoever looks for a key bundle gets that of the replaced key, whatever a thief or bad nodes do. */
class SuccessionNetworkTest {
    static final SecureRandom R = TestPackets.R;
    final SimDht sim = new SimDht(NetworkConditions.PERFECT, 21, DhtConfig.DEFAULT);

    List<SimDht.Node> network(int n) {
        SimDht.Node first = sim.add();
        for (int i = 1; i < n; i++) {
            sim.join(List.of(first.destination()));
        }
        sim.await(first.dht().bootstrap(List.of(sim.nodes.get(1).destination())));
        return sim.nodes;
    }

    void storeCertificate(MailNetwork by, Succession s) {
        var fs = TestPackets.parts(s).stream().map(by::store).toList();
        for (var f : fs) {
            assertTrue(sim.await(f).ok());
        }
    }

    @Test
    void theNewKeyWins() {
        List<SimDht.Node> ns = network(25);
        long now = sim.scheduler.now();
        TestPackets.Replaced id = new TestPackets.Replaced(now);
        Bytes32 bkey = id.before(now).bkey();
        assertTrue(sim.await(ns.get(1).dht().store(id.before(now - 1000))).ok());
        assertFalse(sim.await(ns.get(1).dht().store(id.after(now))).ok(), "without the certificate");
        storeCertificate(ns.get(1).dht(), id.certificate);
        assertTrue(sim.await(ns.get(1).dht().store(id.after(now))).ok());
        // the thief stores later ones, at every node that takes them
        assertFalse(sim.await(ns.get(2).dht().store(id.before(now + 50_000))).ok());
        KeyBundle got = sim.await(ns.get(3).dht().retrieveBundle(bkey)).orElseThrow();
        assertArrayEquals(id.after(now).kemPublicKey(), got.kemPublicKey());
        assertTrue(got.isReplaced());
        assertEquals(id.second.publicKey(), got.signingKey());
        assertEquals(id.second.publicKey(),
                sim.await(ns.get(4).dht().retrieveSuccession(bkey, id.certificate.hash())).orElseThrow().signingKey());
        assertTrue(sim.await(ns.get(4).dht().retrieveSuccession(bkey, Bytes32.random(R))).isEmpty());
    }

    /** One honest node with the certificate is enough, whatever the others answer. */
    @Test
    void badNodesCannotHideOrForgeIt() {
        List<SimDht.Node> ns = network(12);
        long now = sim.scheduler.now();
        TestPackets.Replaced id = new TestPackets.Replaced(now);
        KeyBundle stolen = id.before(now + 1000);
        // looks like a bundle of a replaced key, but no reserve key has signed for it
        TestPackets.Replaced thief = new TestPackets.Replaced(now + 5000);
        byte[] cert = Succession.create(i2p.tegami.crypto.Address.keyHash(id.first.publicKey()), id.reserve,
                thief.second.publicKey(), now + 5000, R).encode();
        cert[cert.length - 5] ^= 1;
        Succession forged;
        try {
            forged = Succession.decode(cert);
        } catch (i2p.tegami.protocol.MalformedPacketException e) {
            throw new AssertionError(e);
        }
        KeyBundle made = KeyBundle.create(thief.second, forged, TestPackets.KEM, now + 5000, now + 9000, 0, R)
                .withWork(18);
        assertEquals(stolen.bkey(), made.bkey());
        for (SimDht.Node n : ns.subList(2, 12)) {
            n.messenger().setRequestHandler((from, p) -> {
                if (p instanceof RetrieveRequest q && q.dataType() == DataPacket.TYPE_BUNDLE) {
                    return Reply.of(n.hashCode() % 2 == 0 ? stolen : made);
                }
                if (p instanceof RetrieveRequest q && q.dataType() == DataPacket.TYPE_SUCCESSION) {
                    return Reply.of(TestPackets.parts(forged).get(q.minPow()));
                }
                return n.dht().handle(from, p);
            });
        }
        SimDht.Node honest = ns.get(1);
        for (var p : TestPackets.parts(id.certificate)) {
            assertEquals(Status.SUCCESS, honest.dht().storage().store(p, now));
        }
        assertEquals(Status.SUCCESS, honest.dht().storage().store(id.after(now), now));
        KeyBundle got = sim.await(ns.get(0).dht().retrieveBundle(stolen.bkey())).orElseThrow();
        assertEquals(id.second.publicKey(), got.signingKey());
    }

    /** A node that comes later gets the certificate along with the bundle that needs it. */
    @Test
    void certificatesAreReplicated() {
        List<SimDht.Node> ns = network(6);
        long now = sim.scheduler.now();
        TestPackets.Replaced id = new TestPackets.Replaced(now);
        storeCertificate(ns.get(1).dht(), id.certificate);
        assertTrue(sim.await(ns.get(1).dht().store(id.after(now))).ok());
        SimDht.Node late = sim.join(List.of(ns.get(0).destination()));
        sim.run(2 * 3_600_000L);
        assertEquals(1, late.dht().storage().successionKeys().size());
        assertTrue(late.dht().storage().bundle(id.after(now).bkey()).isReplaced());
    }

    @Test
    void throughRelays() throws Exception {
        List<SimDht.Node> ns = network(20);
        for (SimDht.Node x : ns) {
            x.dht().enableRelaying(RelayKeys.load(null, x.destination(), x.transport().signingSeed(), new SecureRandom()));
        }
        RelayedNetwork owner = relayed(ns.get(3));
        RelayedNetwork reader = relayed(ns.get(9));
        long now = sim.scheduler.now();
        TestPackets.Replaced id = new TestPackets.Replaced(now);
        assertTrue(sim.await(owner.store(id.before(now - 1000))).ok());
        storeCertificate(owner, id.certificate);
        assertTrue(sim.await(owner.store(id.after(now))).ok());
        KeyBundle got = sim.await(reader.retrieveBundle(id.after(now).bkey())).orElseThrow();
        assertEquals(id.certificate.hash(), got.succession());
        got.verifyWith(sim.await(reader.retrieveSuccession(got.bkey(), got.succession())).orElseThrow());
    }

    private RelayedNetwork relayed(SimDht.Node n) {
        RelayedNetwork r = new RelayedNetwork(n.dht(), new Relays(n.dht(), Relays.Settings.DEFAULT, new SecureRandom()),
                () -> false);
        sim.await(r.relays().refresh());
        return r;
    }
}
