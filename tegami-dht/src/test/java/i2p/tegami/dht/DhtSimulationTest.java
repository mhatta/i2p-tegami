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

import static i2p.tegami.dht.TestPackets.DAY;
import static i2p.tegami.dht.TestPackets.R;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.transport.sim.NetworkConditions;

/**
 * The M3 completion criterion (implementation plan, section 4): on a
 * simulated network of 50 nodes, stored items can be retrieved even as nodes
 * leave and join. The network delays every datagram by 0.5 to 3 s and loses
 * 5 % of them (NetworkConditions.I2P_LIKE); time is virtual.
 */
class DhtSimulationTest {
    static final long MINUTE = 60_000L;
    static final long HOUR = 60 * MINUTE;

    SimDht sim;
    List<I2PDestination> builtins;

    void network(NetworkConditions c, long seed, DhtConfig config, int size) {
        sim = new SimDht(c, seed, config);
        List<SimDht.Node> first = List.of(sim.add(), sim.add(), sim.add());
        builtins = new ArrayList<>();
        for (SimDht.Node n : first) {
            builtins.add(n.destination());
        }
        for (SimDht.Node n : first) {
            sim.await(n.dht().bootstrap(builtins));
            n.dht().start();
        }
        while (sim.nodes.size() < size) {
            sim.join(builtins);
        }
    }

    SimDht.Node randomOnline() {
        List<SimDht.Node> on = sim.online();
        return on.get(sim.random.nextInt(on.size()));
    }

    @Test
    void itemsSurviveChurn() {
        network(NetworkConditions.I2P_LIKE, 11, DhtConfig.DEFAULT, 50);
        List<SimDht.Node> original = new ArrayList<>(sim.nodes);

        List<TestPackets.Mail> mails = new ArrayList<>();
        Bytes32[] mailboxes = {Bytes32.random(R), Bytes32.random(R)};
        List<KeyBundle> bundles = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            TestPackets.Mail m = TestPackets.mail();
            mails.add(m);
            assertTrue(sim.await(randomOnline().dht().store(m.packet())).ok());
            assertTrue(sim.await(randomOnline().dht().store(m.entry(mailboxes[i % 2]))).ok());
        }
        for (int i = 0; i < 5; i++) {
            KeyBundle b = TestPackets.bundle(CompositeSignature.generate(R), sim.scheduler.now());
            bundles.add(b);
            assertTrue(sim.await(randomOnline().dht().store(b)).ok());
        }

        // every 30 minutes for 5 hours, 3 of the first nodes leave for good
        // (not the built-in ones) and 3 new ones join
        Set<SimDht.Node> left = new HashSet<>();
        for (int round = 0; round < 10; round++) {
            sim.run(30 * MINUTE);
            for (int i = 0; i < 3; i++) {
                SimDht.Node n;
                do {
                    n = original.get(sim.random.nextInt(original.size()));
                } while (builtins.contains(n.destination()) || left.contains(n));
                sim.leave(n);
                left.add(n);
            }
            for (int i = 0; i < 3; i++) {
                sim.join(builtins);
            }
        }
        sim.run(2 * HOUR);
        assertEquals(30, left.size(), "30 of the first 50 nodes have gone");
        assertEquals(50, sim.online().size());

        SimDht.Node reader = sim.join(builtins);
        for (TestPackets.Mail m : mails) {
            EmailPacket e = sim.await(reader.dht().retrieveEmail(m.key())).orElse(null);
            assertNotNull(e, "Email packet lost");
        }
        for (int i = 0; i < 2; i++) {
            assertEquals(10, sim.await(reader.dht().retrieveIndex(mailboxes[i])).size());
        }
        for (KeyBundle b : bundles) {
            assertTrue(sim.await(reader.dht().retrieveBundle(b.bkey())).isPresent());
        }
        // replication keeps at least about k copies; nodes that are no longer
        // among the k closest keep theirs until expiry, as in Bote
        int min = Integer.MAX_VALUE;
        int max = 0;
        for (TestPackets.Mail m : mails) {
            int holders = 0;
            for (SimDht.Node n : sim.online()) {
                holders += n.dht().storage().email(m.key()) != null ? 1 : 0;
            }
            min = Math.min(min, holders);
            max = Math.max(max, holders);
        }
        System.out.println("churn: holders of each Email packet: " + min + " to " + max + " of 50");
        assertTrue(min >= 15, "holders: " + min);
    }

    @Test
    void deletionReachesNodesThatWereAway() {
        network(NetworkConditions.I2P_LIKE, 12, DhtConfig.DEFAULT, 30);
        TestPackets.Mail m = TestPackets.mail();
        assertTrue(sim.await(randomOnline().dht().store(m.packet())).ok());
        List<SimDht.Node> holders = new ArrayList<>();
        for (SimDht.Node n : sim.online()) {
            if (n.dht().storage().email(m.key()) != null) {
                holders.add(n);
            }
        }
        List<SimDht.Node> away = holders.subList(0, 5);
        for (SimDht.Node n : away) {
            n.transport().setOnline(false);
        }
        SimDht.Node deleter = randomOnline();
        while (away.contains(deleter)) {
            deleter = randomOnline();
        }
        int confirmed = sim.await(deleter.dht().deleteEmail(m.key(), m.da()));
        // With 5 % loss each way, a lookup misses a few holders and some D
        // answers are lost; what matters is that the deletion spreads later.
        assertTrue(confirmed >= 1, "confirmed: " + confirmed);
        for (SimDht.Node n : away) {
            assertNotNull(n.dht().storage().email(m.key()), "was away and still holds it");
            n.transport().setOnline(true);
        }
        sim.run(2 * HOUR);
        for (SimDht.Node n : sim.online()) {
            assertEquals(null, n.dht().storage().email(m.key()), "a node still holds the deleted packet");
        }
        for (SimDht.Node n : away) {
            assertEquals(Status0.OK, Status0.of(n.dht().storage().deletionQuery(m.key()).status()));
        }
    }

    /** Spec 9.6: replication does not extend the retention; spec 7.7: everything goes after 100 days. */
    @Test
    void replicationKeepsTheOriginalTime() {
        DhtConfig slow = new DhtConfig(20, 10, 100, Duration.ofMinutes(5), Duration.ofHours(24), Duration.ofHours(6),
                Duration.ofMinutes(30), Duration.ofSeconds(1), 3, 3, 0, 10_000, 100_000, 100_000, 1_000_000,
                Duration.ofDays(100), 500, Duration.ofSeconds(10));
        network(NetworkConditions.I2P_LIKE, 13, slow, 10);
        long t0 = sim.scheduler.now();
        TestPackets.Mail m = TestPackets.mail();
        assertTrue(sim.await(randomOnline().dht().store(m.packet())).ok());
        sim.run(50 * DAY);
        List<SimDht.Node> late = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            late.add(sim.join(builtins));
        }
        sim.run(DAY);
        for (SimDht.Node n : late) {
            EmailPacket e = n.dht().storage().email(m.key());
            assertNotNull(e, "a node that joined later got a replica");
            assertTrue(Math.abs(e.time() - t0) < 10 * MINUTE, "with the original TIME");
        }
        sim.run(49 * DAY + 2 * HOUR);
        for (SimDht.Node n : sim.online()) {
            assertEquals(null, n.dht().storage().email(m.key()), "expired after 100 days");
        }
    }

    /** Status of a reply, as a small enum for readable assertions. */
    enum Status0 {
        OK, OTHER;

        static Status0 of(i2p.tegami.protocol.comm.Status s) {
            return s == i2p.tegami.protocol.comm.Status.SUCCESS ? OK : OTHER;
        }
    }
}
