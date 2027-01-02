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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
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
    SimDht sim = new SimDht(NetworkConditions.PERFECT, 11, DhtConfig.DEFAULT);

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

    /** One bad path must not cost the minutes until all looks have come back; the second goes through other relays. */
    @Test
    void aLateStoreIsSentAgainThroughOthers() throws Exception {
        List<SimDht.Node> ns = relayingNetwork(9);
        RelayedNetwork a = client(ns.get(0), false);
        sim.await(a.relays().refresh());
        List<I2PDestination> last = new ArrayList<>();
        for (SimDht.Node x : ns.subList(1, 9)) {
            x.messenger().setRequestHandler((from, p) -> {
                if (p instanceof RelayRequest r && carriesStore(x, r)) {
                    last.add(x.destination());
                    if (last.size() == 1) {
                        return i2p.tegami.transport.Reply.of(Status.SUCCESS); // taken, and dropped
                    }
                }
                return x.dht().handle(from, p);
            });
        }
        for (int i = 0; i < 20; i++) {
            last.clear();
            TestPackets.Mail m = TestPackets.mail();
            long start = sim.scheduler.now();
            assertTrue(sim.await(a.store(i % 2 == 0 ? m.packet() : m.entry(Bytes32.random(R)))).ok());
            long took = sim.scheduler.now() - start;
            assertEquals(2, last.size(), "sent twice");
            assertNotEquals(last.get(0), last.get(1));
            assertTrue(took < 60_000, "took " + took);
            sim.run(120_000);
        }
    }

    /** What arrives in the usual time is sent once. */
    @Test
    void aStoreThatArrivesIsNotSentAgain() throws Exception {
        List<SimDht.Node> ns = relayingNetwork(9);
        RelayedNetwork a = client(ns.get(0), false);
        sim.await(a.relays().refresh());
        int[] stores = {0};
        for (SimDht.Node x : ns.subList(1, 9)) {
            x.messenger().setRequestHandler((from, p) -> {
                stores[0] += p instanceof RelayRequest r && carriesStore(x, r) ? 1 : 0;
                return x.dht().handle(from, p);
            });
        }
        for (int i = 0; i < 20; i++) {
            assertTrue(sim.await(a.store(TestPackets.mail().packet())).ok());
            sim.run(200_000);
        }
        assertEquals(20, stores[0]);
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

    /** With few relays, as in a young network, one lost datagram must not end relaying for an hour. */
    @Test
    void aRelayThatMissesARequestStaysKnown() throws Exception {
        List<SimDht.Node> ns = relayingNetwork(4);
        RelayedNetwork a = client(ns.get(0), false);
        sim.await(a.relays().refresh());
        assertEquals(3, a.relays().known());
        TestPackets.Mail m = TestPackets.mail();
        assertTrue(sim.await(a.store(m.packet())).ok());
        int[] lost = new int[1];
        for (SimDht.Node x : ns.subList(1, 4)) {
            boolean[] once = new boolean[1];
            x.messenger().setRequestHandler((from, p) -> {
                if (p instanceof RelayRequest && from.equals(ns.get(0).destination()) && !once[0]) {
                    once[0] = true;
                    lost[0]++;
                    return null;
                }
                return x.dht().handle(from, p);
            });
        }
        // which relay comes first is drawn at random: go on until each has been
        for (int i = 0; i < 300 && lost[0] < 3; i++) {
            try {
                sim.await(a.retrieveEmailAt(m.key()));
            } catch (CompletionException e) {
                // both attempts met a relay that missed it
            }
        }
        assertEquals(3, lost[0], "each missed one");
        assertEquals(3, a.relays().known());
        assertTrue(sim.await(a.retrieveEmailAt(m.key())).value().isPresent());
    }

    @Test
    void aRelayThatIsGoneIsDroppedAndTakenBackWhenItReturns() throws Exception {
        List<SimDht.Node> ns = relayingNetwork(5);
        RelayedNetwork a = client(ns.get(0), false);
        sim.await(a.relays().refresh());
        assertEquals(4, a.relays().known());
        SimDht.Node gone = ns.get(2);
        gone.messenger().setRequestHandler((from, p) -> p instanceof RelayRequest ? null : gone.dht().handle(from, p));
        TestPackets.Mail m = TestPackets.mail();
        for (int i = 0; i < 300 && a.relays().known() == 4; i++) {
            try {
                sim.await(a.retrieveEmailAt(m.key()));
            } catch (CompletionException e) {
                // met the one that is gone twice
            }
        }
        assertEquals(3, a.relays().known());
        sim.await(a.relays().refresh());
        assertEquals(3, a.relays().known(), "not asked again at once");
        // a fetch answered through others leaves its first try to run out, which counts against the relay once more
        sim.run(120_000);
        gone.messenger().setRequestHandler(gone.dht()::handle);
        for (int i = 0; i < 2 && a.relays().known() == 3; i++) {
            sim.run(Relays.ASK_AGAIN_MILLIS);
            sim.await(a.relays().refresh());
        }
        assertEquals(4, a.relays().known());
    }

    /** On a small network each relay counts: one lost answer must not hide a relay for long. */
    @Test
    void aRelayWhoseRecordWasLostIsAskedAgainSoon() throws Exception {
        List<SimDht.Node> ns = relayingNetwork(5);
        RelayedNetwork a = client(ns.get(0), false);
        SimDht.Node unlucky = ns.get(2);
        unlucky.messenger().setRequestHandler((from, p) -> null);
        sim.await(a.relays().refresh());
        assertEquals(3, a.relays().known());
        unlucky.messenger().setRequestHandler(unlucky.dht()::handle);
        sim.run(90_000);
        sim.await(a.relays().refresh());
        assertEquals(4, a.relays().known(), "within two minutes, though the routing table leaves it alone for now");

        // one that stays away is asked less and less often
        SimDht.Node away = ns.get(3);
        int[] asked = {0};
        away.messenger().setRequestHandler((from, p) -> {
            asked[0] += p instanceof i2p.tegami.protocol.comm.NodeRecordRequest ? 1 : 0;
            return null;
        });
        RelayedNetwork b = client(ns.get(1), false);
        for (int i = 0; i < 60; i++) {
            b.relays().refresh();
            sim.run(Relays.ASK_AGAIN_MILLIS);
        }
        assertEquals(3, b.relays().known());
        assertTrue(asked[0] >= 8 && asked[0] <= 12, "asked " + asked[0] + " times in two hours");
    }

    /** A request that is lost on its way must not cost the whole minute and a half. */
    @Test
    void aFetchThatTakesLongIsTriedThroughOthersToo() throws Exception {
        List<SimDht.Node> ns = relayingNetwork(8);
        RelayedNetwork a = client(ns.get(0), false);
        sim.await(a.relays().refresh());
        TestPackets.Mail m = TestPackets.mail();
        assertTrue(sim.await(a.store(m.packet())).ok());
        int[] lose = {1};
        for (SimDht.Node x : ns.subList(1, 8)) {
            x.messenger().setRequestHandler((from, p) -> {
                if (p instanceof RelayRequest && lose[0] > 0) {
                    lose[0]--;
                    return i2p.tegami.transport.Reply.of(Status.SUCCESS); // taken, and dropped
                }
                return x.dht().handle(from, p);
            });
        }
        long start = sim.scheduler.now();
        assertTrue(sim.await(a.retrieveEmailAt(m.key())).value().isPresent());
        long took = sim.scheduler.now() - start;
        assertEquals(0, lose[0]);
        assertTrue(took >= RelayedNetwork.HEDGE_MILLIS && took < 45_000, "took " + took);
    }

    /** One node that does not answer must not hold up what the others said. */
    @Test
    void oneSilentNodeDoesNotHoldUpAnAnswer() throws Exception {
        List<SimDht.Node> ns = relayingNetwork(9);
        Bytes32 mbx = Bytes32.random(R);
        TestPackets.Mail m = TestPackets.mail();
        assertTrue(sim.await(ns.get(0).dht().store(m.entry(mbx))).ok());
        ns.get(5).messenger().setRequestHandler((from, p) -> null);
        long start = sim.scheduler.now();
        assertEquals(1, sim.await(ns.get(0).dht().retrieveIndex(mbx)).size());
        long took = sim.scheduler.now() - start;
        assertTrue(took < DhtConfig.DEFAULT.findTimeout().toMillis(), "took " + took);
    }

    /** Relays that drop what they were to store in a mailbox with more than a page of entries (0.5.0 took a full page for a yes). */
    @Test
    void anIndexEntryThatIsLostInAFullMailboxIsNoticed() throws Exception {
        List<SimDht.Node> ns = relayingNetwork(8);
        RelayedNetwork a = client(ns.get(0), false);
        sim.await(a.relays().refresh());
        Bytes32 mbx = Bytes32.random(R);
        for (int i = 0; i < 150; i++) {
            TestPackets.Mail other = TestPackets.mail();
            for (SimDht.Node x : ns) {
                x.dht().storage().store(other.entry(mbx), sim.scheduler.now());
            }
        }
        sim.run(1_000);
        assertTrue(sim.await(a.store(TestPackets.mail().entry(mbx))).ok(), "stored, and found in it");
        for (SimDht.Node x : ns.subList(1, 8)) {
            x.messenger().setRequestHandler((from, p) -> p instanceof RelayRequest r && carriesStore(x, r)
                    ? i2p.tegami.transport.Reply.of(Status.SUCCESS) : x.dht().handle(from, p));
        }
        assertFalse(sim.await(a.store(TestPackets.mail().entry(mbx))).ok(), "taken, but never stored");
    }

    private boolean carriesStore(SimDht.Node x, RelayRequest r) {
        for (byte[] seed : x.dht().relayService().keys().openingSeeds(sim.scheduler.now())) {
            try {
                return RelayLayer.open(seed, r.sealed(), TestPackets.P).inner() instanceof StoreRequest;
            } catch (i2p.tegami.crypto.DecryptionException | i2p.tegami.protocol.MalformedPacketException e) {
                // another key
            }
        }
        return false;
    }

    /** Every datagram between relays is lost once, or its answer is: the path holds all the same, and nothing is done twice. */
    @Test
    void lostDatagramsBetweenRelaysAreSentAgain() throws Exception {
        for (boolean answerLost : new boolean[] {false, true}) {
            sim = new SimDht(NetworkConditions.PERFECT, 12, DhtConfig.DEFAULT);
            List<SimDht.Node> ns = relayingNetwork(8);
            RelayedNetwork a = client(ns.get(0), false);
            sim.await(a.relays().refresh());
            java.util.Set<Bytes32> once = new java.util.HashSet<>();
            int[] lost = {0};
            for (SimDht.Node x : ns) {
                x.messenger().setRequestHandler((from, p) -> {
                    if ((p instanceof RelayRequest || p instanceof i2p.tegami.protocol.comm.RelayReturn) && once.add(p.cid())) {
                        lost[0]++;
                        if (answerLost) {
                            x.dht().handle(from, p);
                        }
                        return null;
                    }
                    return x.dht().handle(from, p);
                });
            }
            TestPackets.Mail m = TestPackets.mail();
            CompletableFuture<Void> sent = a.relays().send(new StoreRequest(Bytes32.random(R), m.packet()));
            sim.await(sent);
            sim.run(60_000);
            assertTrue(ns.stream().anyMatch(x -> x.dht().storage().email(m.key()) != null));
            assertEquals(2, lost[0]);
            Object[] r = sim.await(a.relays().fetch(i2p.tegami.protocol.data.DataPacket.TYPE_EMAIL, m.key(), 0, IndexCursor.START));
            assertEquals(i2p.tegami.protocol.relay.ReturnData.FOUND, r[0]);
            assertTrue(lost[0] >= 6, "on each of the ways: " + lost[0]);
            assertEquals(7, a.relays().known(), "nobody was dropped for it");
        }
    }

    /** At the start no relay is known: what the client does then waits for them instead of going directly. */
    @Test
    void anOperationWaitsForRelaysAtTheStart() throws Exception {
        List<SimDht.Node> ns = relayingNetwork(8);
        for (boolean fallback : new boolean[] {true, false}) {
            RelayedNetwork a = client(ns.get(0), fallback);
            int[] direct = {0};
            for (SimDht.Node x : ns.subList(1, 8)) {
                x.messenger().setRequestHandler((from, p) -> {
                    if (from.equals(ns.get(0).destination()) && p instanceof i2p.tegami.protocol.comm.RetrieveRequest) {
                        direct[0]++;
                    }
                    return x.dht().handle(from, p);
                });
            }
            CompletableFuture<DhtNode.IndexPage> f = a.retrieveIndex(Bytes32.random(R), 0, IndexCursor.START);
            assertTrue(sim.await(f).entries().isEmpty());
            assertTrue(a.relayed());
            assertEquals(0, direct[0], "nothing went out in its own name");
        }
    }

    @Test
    void withoutRelaysOnlyTheFirstOperationsWait() throws Exception {
        List<SimDht.Node> ns = relayingNetwork(4);
        ns.forEach(x -> x.dht().enableRelaying(null));
        RelayedNetwork a = client(ns.get(0), true);
        long start = sim.scheduler.now();
        sim.await(a.retrieveIndex(Bytes32.random(R), 0, IndexCursor.START));
        long first = sim.scheduler.now() - start;
        assertTrue(first >= RelayedNetwork.WAIT_MILLIS && first < RelayedNetwork.WAIT_MILLIS + 5_000, "took " + first);
        start = sim.scheduler.now();
        sim.await(a.retrieveIndex(Bytes32.random(R), 0, IndexCursor.START));
        assertTrue(sim.scheduler.now() - start < 5_000);
    }
}
