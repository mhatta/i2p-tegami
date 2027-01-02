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

import static i2p.tegami.dht.TestPackets.R;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.comm.DeletionQuery;
import i2p.tegami.protocol.comm.FindCloseNodes;
import i2p.tegami.protocol.comm.RetrieveRequest;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.PeerList;
import i2p.tegami.transport.Reply;
import i2p.tegami.transport.sim.NetworkConditions;

/** Attackers with many nodes, against the region around a key and the separate paths of a lookup (spec 6.1, 6.8). */
class SybilTest {
    private static final int K = DhtConfig.DEFAULT.k();
    private SimDht sim = new SimDht(NetworkConditions.I2P_LIKE, 5, DhtConfig.DEFAULT);
    private final List<I2PDestination> first = new ArrayList<>();
    private final Set<I2PDestination> hostile = new HashSet<>();

    private void network(int size) {
        for (int i = 0; i < 3; i++) {
            first.add(sim.add().destination());
        }
        sim.nodes.forEach(n -> sim.await(n.dht().bootstrap(first)));
        while (sim.nodes.size() < size) {
            sim.await(sim.add().dht().bootstrap(first));
        }
    }

    private static void sample(SimDht s, DhtNode n) {
        for (int i = 0; i < Region.SAMPLES; i++) {
            s.await(n.sampleNetwork());
        }
    }

    private static BigInteger distance(Bytes32 key, I2PDestination d) {
        return Distance.value(key).xor(Distance.value(d.nodeId()));
    }

    /**
     * Nodes nearer to {@code key} than {@code within}, which say that they
     * store everything, have nothing, and know only each other.
     */
    private void crowd(Bytes32 key, BigInteger within, int count) {
        for (int i = 0; i < count; i++) {
            SimDht.Node n = sim.add(d -> distance(key, d).compareTo(within) < 0);
            sim.await(n.dht().bootstrap(first));
            hostile.add(n.destination());
        }
        for (SimDht.Node n : sim.nodes) {
            if (hostile.contains(n.destination())) {
                n.messenger().setRequestHandler((from, req) -> {
                    if (req instanceof RetrieveRequest || req instanceof DeletionQuery) {
                        return Reply.of(Status.NO_DATA);
                    }
                    if (req instanceof FindCloseNodes f) {
                        return Reply.of(new PeerList(hostile.stream().sorted(Distance.byDistanceTo(f.key())).limit(K)
                                .map(d -> new PeerList.Peer(d, Protocol.VERSION)).toList()));
                    }
                    return Reply.of(Status.SUCCESS);
                });
            }
        }
    }

    @Test
    void theSizeOfTheNetworkIsEstimated() {
        network(120);
        DhtNode n = sim.nodes.get(50).dht();
        for (int i = 1; i < Region.ENOUGH; i++) {
            sim.await(n.sampleNetwork());
            assertEquals(0, n.networkSize());
        }
        sample(sim, n);
        assertTrue(n.networkSize() > 60 && n.networkSize() < 160, "" + n.networkSize());

        SimDht small = new SimDht(NetworkConditions.PERFECT, 5, DhtConfig.DEFAULT);
        SimDht.Node a = small.add();
        for (int i = 0; i < 7; i++) {
            small.await(small.add().dht().bootstrap(List.of(a.destination())));
        }
        sample(small, a.dht());
        assertEquals(8, a.dht().networkSize());
    }

    /** Chance alone seldom makes a key look crowded, or every store would cost more. */
    @Test
    void aKeyIsSeldomCrowdedByChance() {
        List<I2PDestination> all = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            all.add(TestPackets.destination(R));
        }
        int crowded = 0;
        for (int round = 0; round < 20; round++) { // a single estimate can be so low that a third of the keys look crowded
            Region r = new Region(K);
            for (int i = 0; i < Region.SAMPLES; i++) {
                Bytes32 key = Bytes32.random(R);
                all.sort(Distance.byDistanceTo(key));
                r.sample(key, all.subList(0, K));
            }
            for (int i = 0; i < 100; i++) {
                Bytes32 key = Bytes32.random(R);
                all.sort(Distance.byDistanceTo(key));
                crowded += r.crowded(key, all.subList(0, K)) == null ? 0 : 1;
            }
        }
        assertTrue(crowded < 240, crowded + " of 2000"); // some 54 on average
    }

    /** All of the closest nodes, and many more near them, belong to somebody who wants a key bundle to disappear. */
    @Test
    void aBundleIsFoundAlthoughItsKeyIsCrowded() {
        network(120);
        KeyBundle b = TestPackets.bundle(CompositeSignature.generate(R), sim.scheduler.now());
        BigInteger near = distance(b.bkey(), sim.trueClosest(b.bkey(), 1).get(0));
        crowd(b.bkey(), near, 2 * K);
        DhtNode owner = sim.nodes.get(40).dht();
        DhtNode reader = sim.nodes.get(41).dht();
        assertTrue(sim.await(owner.store(b)).ok(), "the attacker says so");
        sim.run(120_000);
        assertFalse(sim.await(reader.retrieveBundle(b.bkey())).isPresent(), "lost, as long as the size is not known");

        sample(sim, owner);
        sample(sim, reader);
        assertTrue(owner.networkSize() < 240, "" + owner.networkSize());
        assertTrue(sim.await(owner.store(b)).ok());
        sim.run(120_000);
        long holders = sim.nodes.stream().filter(n -> !hostile.contains(n.destination())
                && n.dht().storage().bundle(b.bkey()) != null).count();
        // as many as chance put into the region: some 20, but now and then only 7; without the defence it is none
        assertTrue(holders >= 3, holders + " honest nodes have it");
        assertTrue(sim.await(reader.retrieveBundle(b.bkey())).isPresent()
                || sim.await(reader.retrieveBundle(b.bkey())).isPresent());

        // and goes on from node to node
        SimDht.Node holder = sim.nodes.stream().filter(n -> !hostile.contains(n.destination())
                && n.dht().storage().bundle(b.bkey()) != null).findFirst().orElseThrow();
        sample(sim, holder.dht());
        assertTrue(holder.dht().peersFor(b.bkey()).stream().anyMatch(d -> !hostile.contains(d)));
    }

    /** The attacker has seven times as many nodes as the others in the whole region, not only next to the key. */
    @Test
    void aBundleIsFoundAlthoughItsRegionIsFull() {
        network(120);
        KeyBundle b = TestPackets.bundle(CompositeSignature.generate(R), sim.scheduler.now());
        crowd(b.bkey(), Distance.KEY_SPACE.multiply(BigInteger.valueOf(K)).divide(BigInteger.valueOf(120)), 7 * K);
        DhtNode owner = sim.nodes.get(40).dht();
        DhtNode reader = sim.nodes.get(41).dht();
        sample(sim, owner);
        sample(sim, reader);
        assertTrue(sim.await(owner.store(b)).ok());
        sim.run(120_000);
        // whom it asks is chance: about once in a thousand times nobody who has it, or too few answer
        assertTrue(sim.await(reader.retrieveBundle(b.bkey())).isPresent()
                || sim.await(reader.retrieveBundle(b.bkey())).isPresent());
    }

    /**
     * Of the keys that are looked up at random, a quarter come to where the attacker's nodes are. That must not make the
     * network look larger, for the region would be taken for smaller than it is.
     */
    @Test
    void aPlaceFullOfNodesDoesNotSpoilTheEstimate() {
        for (int round = 0; round < 200; round++) {
            Region r = new Region(K);
            for (int i = 0; i < Region.SAMPLES; i++) {
                // nodes at even distances: 120 in all, or as dense as if there were 960
                int size = R.nextInt(4) == 0 ? 960 : 120;
                Bytes32 key = Bytes32.random(R);
                List<I2PDestination> closest = new ArrayList<>();
                BigInteger far = Distance.KEY_SPACE.multiply(BigInteger.valueOf(K)).divide(BigInteger.valueOf(size));
                while (closest.size() < K) {
                    I2PDestination d = TestPackets.destination(R);
                    if (distance(key, d).compareTo(far) < 0) {
                        closest.add(d);
                    }
                }
                closest.sort(Distance.byDistanceTo(key));
                r.sample(key, closest);
            }
            assertTrue(r.networkSize() < 240, "" + r.networkSize());
        }
    }

    /** Nodes that nobody else knows, named by a few hostile ones, do not hide those that are there. */
    @Test
    void aHostileNodeLeadsOnlyOnePathAstray() {
        // no datagram gets lost here: a node whose answer does not come is left out, and with a loss of 5 % that is up
        // to a third of them, with or without an attacker
        sim = new SimDht(new NetworkConditions(500, 3000, 0), 5, DhtConfig.DEFAULT);
        network(80);
        Bytes32 key = Bytes32.random(R);
        List<I2PDestination> honest = sim.trueClosest(key, K);
        BigInteger near = distance(key, honest.get(0));
        // the attacker's nodes round the key are known to one of its nodes only
        List<I2PDestination> friends = new ArrayList<>();
        for (int i = 0; i < K; i++) {
            SimDht.Node n = sim.add(d -> distance(key, d).compareTo(near) < 0);
            friends.add(n.destination());
        }
        SimDht.Node liar = sim.nodes.stream().filter(n -> n.destination().equals(honest.get(2))).findFirst().orElseThrow();
        List<SimDht.Node> bad = new ArrayList<>(sim.nodes.subList(sim.nodes.size() - K, sim.nodes.size()));
        bad.add(liar);
        for (SimDht.Node n : bad) {
            n.messenger().setRequestHandler((from, req) -> Reply.of(new PeerList(friends.stream()
                    .map(d -> new PeerList.Peer(d, Protocol.VERSION)).toList())));
        }
        SimDht.Node asker = sim.nodes.stream().limit(80).filter(n -> !honest.contains(n.destination())).findFirst().orElseThrow();
        List<I2PDestination> found = sim.await(asker.dht().findClosest(key));
        long there = honest.stream().filter(d -> !d.equals(liar.destination())).filter(found::contains).count();
        assertEquals(K - 1, there, "honest ones, of " + found.size());
    }

    @Test
    void theRegionHoldsAFewOfEachQuarter() {
        Region r = new Region(K);
        Bytes32 key = Bytes32.random(R);
        assertNull(r.radius());
        for (int i = 0; i < Region.ENOUGH; i++) {
            List<I2PDestination> l = new ArrayList<>();
            for (int j = 0; j < 200; j++) {
                l.add(TestPackets.destination(R));
            }
            Bytes32 t = Bytes32.random(R);
            l.sort(Distance.byDistanceTo(t));
            r.sample(t, l.subList(0, K));
        }
        BigInteger radius = r.radius();
        assertNotNull(radius);
        List<Bytes32> ts = Region.targets(key, radius, new java.util.Random(1));
        for (int i = 0; i < 4; i++) {
            BigInteger d = Distance.value(key).xor(Distance.value(ts.get(i)));
            assertTrue(d.compareTo(radius) <= 0);
            assertEquals(i, d.divide(radius.shiftRight(2)).intValue());
        }
    }
}
