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

package i2p.tegami.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.dht.DhtNode;
import i2p.tegami.protocol.data.IndexCursor;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.transport.sim.NetworkConditions;

/** The rest of a long mail is fetched without waiting for the next poll, but not for ever. */
class ArrivingTest {
    @TempDir
    Path tmp;

    /** Which packet takes long to fetch, and when it comes. */
    private Bytes32 slow;
    private long slowUntil;
    private int reads;

    private static byte[] big(int size) {
        byte[] body = new byte[size];
        for (int i = 0; i < body.length; i++) {
            body[i] = (byte) ('a' + MailNet.R.nextInt(26));
        }
        System.arraycopy(HostileNodesTest.mail(""), 0, body, 0, HostileNodesTest.mail("").length);
        return body;
    }

    @Test
    void theRestOfALongMailDoesNotWaitForTheNextPoll() throws Exception {
        MailNet net = new MailNet(NetworkConditions.I2P_LIKE, 5, 8, MailConfig.DEFAULT);
        MailClient a = net.client(tmp.resolve("a"), 0);
        MailClient b = net.client(tmp.resolve("b"), new HostileNodesTest.Net(net.nodes.get(1)) {
            @Override
            public CompletableFuture<DhtNode.IndexPage> retrieveIndex(Bytes32 mbx, int minPow, IndexCursor after) {
                reads++;
                return super.retrieveIndex(mbx, minPow, after);
            }

            @Override
            public CompletableFuture<DhtNode.Located<EmailPacket>> retrieveEmailAt(Bytes32 key) {
                if (slowUntil > 0 && slow == null) {
                    slow = key;
                }
                if (!key.equals(slow)) {
                    return super.retrieveEmailAt(key);
                }
                CompletableFuture<Void> later = new CompletableFuture<>();
                net.scheduler.schedule(Math.max(0, slowUntil - net.scheduler.now()), () -> later.complete(null));
                return later.thenCompose(v -> super.retrieveEmailAt(key));
            }
        });
        Identity alice = a.createIdentity("Alice");
        Identity bob = b.createIdentity("Bob");
        net.await(a.publishBundle(alice));
        net.await(b.publishBundle(bob));
        net.await(b.send(bob, alice.address(), HostileNodesTest.mail("hello"), true));
        for (int i = 0; i < 5 && a.messages(alice).isEmpty(); i++) {
            net.await(a.poll(alice).handle((r, e) -> null));
        }
        assertEquals(1, a.messages(alice).size());

        b.start(Duration.ofHours(12));
        Sending s = new Sending();
        CompletableFuture<MailClient.SendResult> f = a.send(alice, bob.address(), big(200_000), true, s);
        assertTrue(net.scheduler.runUntil(() -> s.stored() >= 5, 3_600_000));
        slowUntil = net.scheduler.now() + 1_200_000;
        CompletableFuture<?> poll = b.poll(bob, true);
        net.await(f);
        assertTrue(net.scheduler.now() < slowUntil - 240_000);
        // all but the one that hangs, though the poll waits for that
        assertTrue(net.scheduler.runUntil(() -> have(b, bob) == s.total() - 1, 240_000), () -> have(b, bob) + " of " + s.total());
        assertFalse(poll.isDone());
        assertTrue(net.scheduler.runUntil(() -> have(b, bob) == 0, 1_800_000));
        assertEquals(1, b.messages(bob).size());
        reads = 0;
        net.scheduler.advance(3_600_000);
        assertEquals(0, reads, "nothing arrives any more");

        // one that never becomes whole
        slowUntil = 0;
        Sending t = new Sending();
        CompletableFuture<MailClient.SendResult> g = a.send(alice, bob.address(), big(800_000), true, t);
        assertTrue(net.scheduler.runUntil(() -> t.stored() >= 5, 3_600_000));
        t.cancel();
        net.failure(g);
        net.scheduler.advance(60_000);
        net.await(b.poll(bob, true).handle((r, e) -> null));
        net.scheduler.advance(600_000);
        assertTrue(reads > 10, "" + reads);
        net.scheduler.advance(1_200_000);
        reads = 0;
        net.scheduler.advance(3_600_000);
        assertEquals(0, reads, "given up after a while");
        assertEquals(1, b.messages(bob).size());
    }

    /**
     * Two identities of one program get mail at the same time. Whoever can watch both mailboxes must not see
     * them read in step: it would tell that they belong together.
     */
    @Test
    void twoIdentitiesAreNotReadInStep() throws Exception {
        MailNet net = new MailNet(NetworkConditions.PERFECT, 6, 8, MailConfig.DEFAULT);
        MailClient a = net.client(tmp.resolve("a"), 0);
        java.util.Map<Bytes32, java.util.List<Long>> times = new java.util.HashMap<>();
        MailClient b = net.client(tmp.resolve("b"), new HostileNodesTest.Net(net.nodes.get(1)) {
            @Override
            public CompletableFuture<DhtNode.IndexPage> retrieveIndex(Bytes32 mbx, int minPow, IndexCursor after) {
                times.computeIfAbsent(mbx, k -> new java.util.ArrayList<>()).add(net.scheduler.now());
                return super.retrieveIndex(mbx, minPow, after);
            }
        });
        Identity alice = a.createIdentity("Alice");
        net.await(a.publishBundle(alice));
        Identity[] ids = {b.createIdentity("Bob"), b.createIdentity("Robert")};
        for (Identity id : ids) {
            net.await(b.publishBundle(id));
            net.await(b.send(id, alice.address(), HostileNodesTest.mail("hello"), true));
        }
        net.await(a.poll(alice));
        assertEquals(2, a.messages(alice).size());
        b.start(Duration.ofHours(12));
        for (Identity id : ids) {
            Sending s = new Sending();
            CompletableFuture<MailClient.SendResult> f = a.send(alice, id.address(), big(800_000), true, s);
            assertTrue(net.scheduler.runUntil(() -> s.stored() >= 5, 3_600_000));
            s.cancel();
            net.failure(f);
        }
        net.scheduler.advance(60_000);
        times.clear();
        for (Identity id : ids) {
            net.await(b.poll(id, true));
        }
        long start = net.scheduler.now();
        net.scheduler.advance(600_000);
        java.util.List<java.util.List<Long>> read = times.values().stream()
                .map(l -> l.stream().filter(t -> t > start).toList()).filter(l -> l.size() > 10).toList();
        assertEquals(2, read.size());
        long together = read.get(0).stream().filter(t -> read.get(1).stream().anyMatch(u -> Math.abs(t - u) < 200)).count();
        assertTrue(together < read.get(0).size() / 4, together + " of " + read.get(0).size());
    }

    private static int have(MailClient c, Identity id) {
        try {
            return c.incoming(id).stream().mapToInt(MailClient.Incoming::have).sum();
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }
}
