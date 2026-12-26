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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.comm.IndexDeleteRequest;
import i2p.tegami.protocol.comm.NodeRecordRequest;
import i2p.tegami.protocol.comm.PeerListRequest;
import i2p.tegami.protocol.comm.Response;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.protocol.data.DeletionInfo;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.PeerList;
import i2p.tegami.transport.sim.NetworkConditions;

/** DHT nodes talking to each other on a small, perfect network. */
class DhtNodeTest {
    final SimDht sim = new SimDht(NetworkConditions.PERFECT, 7, DhtConfig.DEFAULT);

    List<SimDht.Node> network(int n) {
        SimDht.Node first = sim.add();
        List<I2PDestination> builtins = List.of(first.destination());
        for (int i = 1; i < n; i++) {
            sim.join(builtins);
        }
        // let the first node learn the others too
        sim.await(first.dht().bootstrap(List.of(sim.nodes.get(1).destination())));
        return sim.nodes;
    }

    @Test
    void lookupsFindTheTrueClosestNodes() {
        List<SimDht.Node> ns = network(50);
        for (int i = 0; i < 20; i++) {
            Bytes32 key = Bytes32.random(R);
            SimDht.Node from = ns.get(sim.random.nextInt(ns.size()));
            List<I2PDestination> found = sim.await(from.dht().findClosest(key));
            assertEquals(sim.trueClosest(key, 20), found);
        }
    }

    @Test
    void storeRetrieveDeleteEmail() {
        List<SimDht.Node> ns = network(30);
        TestPackets.Mail m = TestPackets.mail();
        DhtNode.StoreProgress p = ns.get(3).dht().storeTracked(m.packet());
        DhtNode.StoreResult early = sim.await(p.enough());
        assertTrue(early.ok());
        assertEquals(3, early.acks(), "the result comes at STORE_MIN_ACK");
        assertFalse(p.all().isDone(), "the other requests are still under way");
        DhtNode.StoreResult r = sim.await(p.all());
        assertTrue(r.ok());
        assertEquals(20, r.nodes());
        assertEquals(20, r.acks());
        int holders = 0;
        for (SimDht.Node n : ns) {
            if (n.dht().storage().email(m.key()) != null) {
                holders++;
            }
        }
        assertEquals(20, holders, "exactly the k closest hold it");

        Optional<EmailPacket> got = sim.await(ns.get(17).dht().retrieveEmail(m.key()));
        assertEquals(m.key(), got.orElseThrow().key());
        assertEquals(Optional.empty(), sim.await(ns.get(17).dht().retrieveEmail(Bytes32.random(R))));

        // every other holder confirms; its own copy, if it is one of the closest, is not counted
        int self = sim.trueClosest(m.key(), 20).contains(ns.get(9).destination()) ? 1 : 0;
        assertEquals(20 - self, sim.await(ns.get(9).dht().deleteEmail(m.key(), m.da())));
        assertEquals(Optional.empty(), sim.await(ns.get(17).dht().retrieveEmail(m.key())));
        Optional<DeletionInfo.Entry> del = sim.await(ns.get(4).dht().queryDeletion(m.key(), m.packet().dv()));
        assertEquals(m.da(), del.orElseThrow().da());
        assertEquals(Optional.empty(), sim.await(ns.get(4).dht().queryDeletion(m.key(), Bytes32.random(R))),
                "a record whose DA does not match the DV is ignored");
    }

    /**
     * After a burst of requests in which each peer lost a datagram, all but
     * one are left alone for a while. If that one does not answer either, the
     * others must be asked, and not the mailbox taken for empty.
     */
    @Test
    void peersLeftAloneAreAskedWhenTheOthersAreSilent() throws Exception {
        List<SimDht.Node> ns = network(25);
        SimDht.Node reader = ns.get(12);
        Bytes32 mbx = Bytes32.random(R);
        while (sim.trueClosest(mbx, 20).contains(reader.destination())) {
            mbx = Bytes32.random(R); // not one that the reader stores itself
        }
        TestPackets.Mail m = TestPackets.mail();
        assertTrue(sim.await(ns.get(3).dht().store(m.entry(mbx))).ok());
        RoutingTable table = reader.dht().routingTable();
        I2PDestination silent = ns.get(5).destination();
        long now = sim.scheduler.now();
        for (Peer p : table.peers()) {
            if (!p.destination().equals(silent)) {
                table.noResponse(p.destination(), now);
            }
        }
        assertEquals(List.of(silent), table.closest(mbx, 20, now));
        ns.get(5).messenger().setRequestHandler((from, p) -> null);
        assertEquals(1, sim.await(reader.dht().retrieveIndex(mbx)).size());
    }

    @Test
    void aMailboxIsNotEmptyWhenNobodyAnswers() throws Exception {
        List<SimDht.Node> ns = network(6);
        SimDht.Node reader = ns.get(2);
        assertTrue(sim.await(reader.dht().retrieveIndex(Bytes32.random(R))).isEmpty());
        for (SimDht.Node n : ns) {
            n.messenger().setRequestHandler((from, p) -> null);
        }
        assertThrows(java.util.concurrent.CompletionException.class,
                () -> sim.await(reader.dht().retrieveIndex(Bytes32.random(R))));
    }

    @Test
    void indexIsMergedAcrossNodes() {
        List<SimDht.Node> ns = network(25);
        Bytes32 mbx = Bytes32.random(R);
        List<TestPackets.Mail> mails = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            TestPackets.Mail m = TestPackets.mail();
            mails.add(m);
            assertTrue(sim.await(ns.get(i).dht().store(m.entry(mbx))).ok());
            sim.run(1000);
        }
        List<IndexPacket.Entry> got = sim.await(ns.get(20).dht().retrieveIndex(mbx));
        assertEquals(5, got.size());
        assertEquals(mails.get(4).key(), got.get(0).key(), "newest first");
        int confirmed = sim.await(ns.get(20).dht().deleteIndexEntries(mbx,
                List.of(new IndexDeleteRequest.Item(mails.get(0).key(), mails.get(0).da()))));
        int self = sim.trueClosest(mbx, 20).contains(ns.get(20).destination()) ? 1 : 0;
        assertEquals(20 - self, confirmed, "all the others");
        assertEquals(4, sim.await(ns.get(20).dht().retrieveIndex(mbx)).size());
    }

    /**
     * Right after start every round trip can take longer than findTimeout
     * (fresh tunnels, lease sets not yet known). A lookup or retrieval that
     * gave up on everyone then would store only locally and find nothing.
     */
    @Test
    void slowRoundTripsAreWaitedForWhenNobodyAnswers() {
        SimDht slow = new SimDht(new NetworkConditions(6_000, 8_000, 0), 9, DhtConfig.DEFAULT);
        SimDht.Node first = slow.add();
        for (int i = 1; i < 5; i++) {
            slow.join(List.of(first.destination()));
        }
        List<SimDht.Node> ns = slow.nodes;
        slow.await(first.dht().bootstrap(List.of(ns.get(1).destination())));
        CompositeSignature.PrivateKey id = CompositeSignature.generate(R);
        KeyBundle b = TestPackets.bundle(id, slow.scheduler.now());
        DhtNode.StoreResult r = slow.await(ns.get(1).dht().store(b));
        assertTrue(r.ok());
        assertEquals(5, r.nodes(), "every node found, though each answer takes 12 to 16 s: " + r);
        assertTrue(r.acks() >= 3, r.toString());
        // a node that joins now does not hold it, and must get it from the slow others
        SimDht.Node reader = slow.join(List.of(first.destination()));
        assertEquals(null, reader.dht().storage().bundle(b.bkey()));
        assertTrue(slow.await(reader.dht().retrieveBundle(b.bkey())).isPresent());
    }

    /** Stores under one key within a minute reuse the lookup: no F requests the second time. */
    @Test
    void storesUnderOneKeyReuseTheLookup() {
        List<SimDht.Node> ns = network(30);
        SimDht.Node from = ns.get(4);
        CompositeSignature.PrivateKey id = CompositeSignature.generate(R);
        KeyBundle b1 = TestPackets.bundle(id, sim.scheduler.now());
        long s0 = from.messenger().stats().sent();
        assertTrue(sim.await(from.dht().storeTracked(b1).all()).ok());
        long first = from.messenger().stats().sent() - s0;
        KeyBundle b2 = TestPackets.bundle(id, sim.scheduler.now() + 1000);
        long s1 = from.messenger().stats().sent();
        DhtNode.StoreResult r = sim.await(from.dht().storeTracked(b2).all());
        long second = from.messenger().stats().sent() - s1;
        assertTrue(r.ok());
        // the node itself may be one of the closest; it stores without a request
        int self = sim.trueClosest(b2.bkey(), 20).contains(from.destination()) ? 1 : 0;
        assertEquals(r.nodes() - self, second, "only the stores, no lookup");
        assertTrue(first > second, first + " then " + second);
    }

    @Test
    void newestBundleWins() {
        List<SimDht.Node> ns = network(25);
        CompositeSignature.PrivateKey id = CompositeSignature.generate(R);
        long now = sim.scheduler.now();
        KeyBundle old = TestPackets.bundle(id, now - TestPackets.DAY);
        KeyBundle neu = TestPackets.bundle(id, now);
        assertTrue(sim.await(ns.get(1).dht().store(old)).ok());
        // a node that holds only the old one must not hide the new one
        assertTrue(sim.await(ns.get(2).dht().store(neu)).ok());
        KeyBundle got = sim.await(ns.get(3).dht().retrieveBundle(old.bkey())).orElseThrow();
        assertEquals(neu.from(), got.from());
    }

    @Test
    void peerListAndNodeRecordRequests() {
        List<SimDht.Node> ns = network(10);
        SimDht.Node a = ns.get(0);
        Response r = sim.await(a.dht().ask(ns.get(5).destination(), PeerListRequest::new));
        PeerList l = (PeerList) dataOrNull(r);
        assertTrue(l.peers().size() >= 5);
        for (PeerList.Peer p : l.peers()) {
            assertTrue(!p.destination().equals(a.destination()), "the asker is not listed back");
        }
        Response o = sim.await(a.dht().ask(ns.get(5).destination(), NodeRecordRequest::new));
        assertEquals(Status.NO_DATA, o.status(), "no node record until relaying (M7)");
    }

    static Object dataOrNull(Response r) {
        try {
            return r.dataPacket(TestPackets.P);
        } catch (Exception e) {
            return null;
        }
    }

    @Test
    void storeWithTooFewNodesIsJudgedOnWhatWasFound() {
        SimDht.Node alone = sim.add();
        DhtNode.StoreResult r = sim.await(alone.dht().store(TestPackets.mail().packet()));
        assertEquals(1, r.nodes());
        assertEquals(1, r.needed());
        assertTrue(r.ok(), "a lone node keeps it itself");
        assertNull(sim.await(alone.dht().retrieveEmail(Bytes32.random(R))).orElse(null));
    }

    /** M5: a node that has left costs a lookup {@code findTimeout}, not the full request timeout. */
    @Test
    void silentNodesDoNotHoldUpALookup() {
        List<SimDht.Node> ns = network(40);
        for (int i = 10; i < 40; i += 2) {
            sim.leave(ns.get(i));
        }
        SimDht.Node from = ns.get(1);
        for (int i = 0; i < 5; i++) {
            Bytes32 key = Bytes32.random(R);
            long t0 = sim.scheduler.now();
            List<I2PDestination> found = sim.await(from.dht().findClosest(key));
            long took = sim.scheduler.now() - t0;
            // with 15 of 40 nodes just gone, now and then one of the 20 is not known to those asked
            List<I2PDestination> hit = new java.util.ArrayList<>(sim.trueClosest(key, 20));
            hit.retainAll(found);
            assertTrue(hit.size() >= 19, "found " + hit.size() + " of the 20 closest");
            assertTrue(took < 30_000, "lookup took " + took + " ms");

            t0 = sim.scheduler.now();
            assertTrue(sim.await(from.dht().retrieveIndex(key)).isEmpty());
            took = sim.scheduler.now() - t0;
            assertTrue(took < 30_000, "index retrieval took " + took + " ms");

            t0 = sim.scheduler.now();
            assertTrue(sim.await(from.dht().retrieveEmail(key)).isEmpty());
            took = sim.scheduler.now() - t0;
            assertTrue(took < 60_000, "email retrieval took " + took + " ms");
        }
    }

    @Test
    void timeoutsRemoveDeadPeers() {
        List<SimDht.Node> ns = network(30); // more than k: a dead peer can be replaced
        SimDht.Node dead = ns.get(4);
        sim.leave(dead);
        SimDht.Node a = ns.get(0);
        assertTrue(a.dht().routingTable().contains(dead.destination()));
        for (int i = 0; i < 3; i++) {
            sim.await(a.dht().ask(dead.destination(), PeerListRequest::new).handle((x, e) -> null));
            sim.run(20 * 60_000); // past the lock
        }
        assertTrue(!a.dht().routingTable().contains(dead.destination()));
    }

    /** With only one peer, losing a few answers must not leave the node alone. */
    @Test
    void theOnlyPeerIsKept() {
        List<SimDht.Node> ns = network(2);
        SimDht.Node a = ns.get(0);
        SimDht.Node b = ns.get(1);
        sim.net.cut(a.destination(), b.destination());
        for (int i = 0; i < 4; i++) {
            sim.await(a.dht().ask(b.destination(), PeerListRequest::new).handle((x, e) -> null));
        }
        assertTrue(a.dht().routingTable().contains(b.destination()));
        sim.net.heal(a.destination(), b.destination());
        assertEquals(List.of(a.destination(), b.destination()).size(),
                sim.await(a.dht().findClosest(Bytes32.random(R))).size(), "still found, though locked");
    }
}
