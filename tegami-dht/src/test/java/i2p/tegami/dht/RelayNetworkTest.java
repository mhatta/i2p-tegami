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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.SecureRandom;
import java.util.List;
import java.util.concurrent.CompletionException;

import org.junit.jupiter.api.Test;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.comm.IndexDeleteRequest;
import i2p.tegami.protocol.comm.RelayRequest;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.protocol.comm.StoreRequest;
import i2p.tegami.protocol.data.IndexCursor;
import i2p.tegami.protocol.relay.RelayLayer;
import i2p.tegami.transport.sim.NetworkConditions;

/** M7: storing, reading and deleting through relays on a simulated network. */
class RelayNetworkTest {
    final SimDht sim = new SimDht(NetworkConditions.PERFECT, 11, DhtConfig.DEFAULT);

    List<SimDht.Node> relayingNetwork(int n) throws Exception {
        SimDht.Node first = sim.add();
        List<I2PDestination> builtins = List.of(first.destination());
        for (int i = 1; i < n; i++) {
            sim.join(builtins);
        }
        sim.await(first.dht().bootstrap(List.of(sim.nodes.get(1).destination())));
        for (SimDht.Node x : sim.nodes) {
            x.dht().enableRelaying(RelayKeys.load(null, x.destination(), x.transport().signingSeed(),
                    new SecureRandom()));
        }
        return sim.nodes;
    }

    RelayedNetwork client(SimDht.Node n, boolean fallback) {
        Relays relays = new Relays(n.dht(), Relays.Settings.DEFAULT, new SecureRandom());
        return new RelayedNetwork(n.dht(), relays, () -> fallback);
    }

    @Test
    void mailIsStoredReadAndDeletedThroughRelays() throws Exception {
        List<SimDht.Node> ns = relayingNetwork(20);
        RelayedNetwork alice = client(ns.get(3), false);
        RelayedNetwork bob = client(ns.get(12), false);
        assertFalse(alice.relayed(), "no records known yet");
        sim.await(alice.relays().refresh());
        sim.await(bob.relays().refresh());
        assertTrue(alice.relayed() && bob.relayed(), "relays known: " + alice.relays().known());

        Bytes32 mbx = Bytes32.random(R);
        TestPackets.Mail m = TestPackets.mail();
        assertTrue(sim.await(alice.store(m.packet())).ok());
        assertTrue(sim.await(alice.store(m.entry(mbx))).ok());
        sim.run(60_000); // the relays' delays

        DhtNode.IndexPage page = sim.await(bob.retrieveIndex(mbx, 0, IndexCursor.START));
        assertEquals(1, page.entries().size());
        assertEquals(m.key(), page.entries().get(0).key());
        DhtNode.Located<?> got = sim.await(bob.retrieveEmailAt(m.key()));
        assertTrue(got.value().isPresent(), "the Email packet came back through the return path");
        assertTrue(got.nodes().isEmpty(), "the reader does not learn the storage nodes");

        Bytes32 dv = m.packet().dv();
        assertTrue(sim.await(alice.queryDeletion(m.key(), dv)).isEmpty(), "not deleted yet");
        sim.await(bob.deleteEmail(m.key(), m.da(), List.of()));
        sim.await(bob.deleteIndexEntries(mbx, List.of(new IndexDeleteRequest.Item(m.key(), m.da()))));
        sim.run(60_000);
        assertTrue(sim.await(alice.queryDeletion(m.key(), dv)).isPresent(), "delivery confirmed through relays");
        assertTrue(sim.await(bob.retrieveIndex(mbx, 0, IndexCursor.START)).entries().isEmpty());
        assertTrue(sim.await(bob.retrieveEmailAt(m.key())).value().isEmpty());
    }

    @Test
    void tooFewRelaysFailOrGoDirectAsAsked() throws Exception {
        List<SimDht.Node> ns = relayingNetwork(6);
        for (SimDht.Node x : ns.subList(1, 6)) {
            x.dht().enableRelaying(null);
        }
        RelayedNetwork strict = client(ns.get(0), false);
        sim.await(strict.relays().refresh());
        TestPackets.Mail m = TestPackets.mail();
        CompletionException e = assertThrows(CompletionException.class, () -> sim.await(strict.store(m.packet())));
        assertTrue(e.getCause() instanceof Relays.NoRelaysException);
        RelayedNetwork lenient = client(ns.get(0), true);
        assertTrue(sim.await(lenient.store(m.packet())).acks() >= 3, "directly, as without relays");
    }

    @Test
    void aRelayTakesALayerOnce() throws Exception {
        List<SimDht.Node> ns = relayingNetwork(6);
        RelayedNetwork a = client(ns.get(0), false);
        sim.await(a.relays().refresh());
        SimDht.Node relay = ns.get(1);
        byte[] kem = relay.dht().relayService().keys().record(sim.scheduler.now()).relayKemPublicKey();
        StoreRequest s = new StoreRequest(Bytes32.random(R), TestPackets.mail().packet());
        RelayRequest r = RelayRequest.unpadded(Bytes32.random(R),
                RelayLayer.execute(0, s).seal(kem, new SecureRandom()));
        Status first = sim.await(ns.get(0).dht().askQuietly(relay.destination(),
                cid -> r.repadded(cid, TestPackets.P, new SecureRandom()))).status();
        Status again = sim.await(ns.get(0).dht().askQuietly(relay.destination(),
                cid -> r.repadded(cid, TestPackets.P, new SecureRandom()))).status();
        assertEquals(Status.SUCCESS, first);
        assertEquals(Status.DUPLICATE, again, "a replayed layer is refused");
    }

    @Test
    void theFetchNodeIsNeverOnTheWayBack() {
        List<List<Integer>> few = Relays.paths(List.of(1, 2, 3), 2, 2);
        assertEquals(List.of(List.of(3, 1), List.of(2, 3)), few, "3 learns who asks either way; 1 never does");
        List<List<Integer>> enough = Relays.paths(List.of(1, 2, 3, 4, 5), 2, 2);
        assertEquals(List.of(List.of(4, 1), List.of(2, 3)), enough);
        List<List<Integer>> longer = Relays.paths(List.of(1, 2, 3, 4), 4, 1);
        assertEquals(List.of(List.of(3, 4, 2, 1), List.of(2)), longer);
    }

    @Test
    void aStoreThatRelaysDropIsNoticed() throws Exception {
        List<SimDht.Node> ns = relayingNetwork(12);
        RelayedNetwork a = client(ns.get(0), false);
        sim.await(a.relays().refresh());
        for (SimDht.Node x : ns.subList(1, 12)) {
            // takes every R and does nothing with it
            x.messenger().setRequestHandler((from, p) -> p instanceof RelayRequest
                    ? i2p.tegami.transport.Reply.of(Status.SUCCESS) : x.dht().handle(from, p));
        }
        assertFalse(sim.await(a.store(TestPackets.mail().packet())).ok(), "taken, but never stored");
    }

    @Test
    void aRelayCarriesOnlySoMuch() throws Exception {
        List<SimDht.Node> ns = relayingNetwork(4);
        SimDht.Node relay = ns.get(1);
        RelayService service = relay.dht().relayService();
        byte[] kem = service.keys().record(sim.scheduler.now()).relayKemPublicKey();
        long now = sim.scheduler.now();
        StoreRequest s = new StoreRequest(Bytes32.random(R), TestPackets.mail().packet());
        int taken = 0;
        for (int i = 0; i < RelayService.MAX_CARRIED_PER_PEER + 20; i++) {
            RelayRequest r = RelayRequest.unpadded(Bytes32.random(R),
                    RelayLayer.execute(4_000_000_000L, s).seal(kem, new SecureRandom()));
            if (service.onRelay(ns.get(0).destination(), r, now).status() == Status.SUCCESS) {
                taken++;
            }
        }
        assertEquals(RelayService.MAX_CARRIED_PER_PEER, taken);
        RelayRequest other = RelayRequest.unpadded(Bytes32.random(R), RelayLayer.execute(0, s).seal(kem, new SecureRandom()));
        assertEquals(Status.SUCCESS, service.onRelay(ns.get(2).destination(), other, now).status(), "others are served");
        sim.run(RelayService.MAX_DELAY_SECONDS * 1000 + 120_000);
        assertEquals(0, service.carried(), "everything is let go in the end");
    }
}
