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
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.dht.DhtNode;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.transport.sim.NetworkConditions;

/** What a mail that does not get through does to the network, and how it ends. */
class SendingTest {
    @TempDir
    Path tmp;

    final MailNet net = new MailNet(NetworkConditions.PERFECT, 5, 8, MailConfig.DEFAULT);
    MailClient a;
    Identity alice;
    Identity bob;
    /** Whether a store fails. */
    java.util.function.Predicate<DataPacket> fails = p -> false;
    /** The Email packets under way; each may have its Index entry beside it. */
    int running;
    int most;
    int stores;

    @BeforeEach
    void start() throws Exception {
        a = net.client(tmp.resolve("a"), new HostileNodesTest.Net(net.nodes.get(0)) {
            @Override
            public CompletableFuture<DhtNode.StoreResult> store(DataPacket p) {
                stores++;
                int one = p instanceof EmailPacket ? 1 : 0;
                running += one;
                most = Math.max(most, running);
                CompletableFuture<Void> later = new CompletableFuture<>();
                net.scheduler.schedule(5000, () -> later.complete(null));
                return later.thenCompose(v -> fails.test(p) ? CompletableFuture.completedFuture(
                        new DhtNode.StoreResult(DhtNode.keyOf(p), 0, 1, 0, Map.of())) : super.store(p))
                        .whenComplete((r, e) -> running -= one);
            }
        });
        alice = a.createIdentity("Alice");
        MailClient b = net.client(tmp.resolve("b"), 1);
        bob = b.createIdentity("Bob");
        net.await(b.publishBundle(bob));
    }

    CompletableFuture<MailClient.SendResult> send(Sending s) {
        byte[] body = new byte[150_000];
        for (int i = 0; i < body.length; i++) {
            body[i] = (byte) ('a' + MailNet.R.nextInt(26));
        }
        System.arraycopy(HostileNodesTest.mail(""), 0, body, 0, HostileNodesTest.mail("").length);
        return a.send(alice, bob.address(), body, true, s);
    }

    /** When the connection was gone, everything is due again at the same time; it goes out in lanes all the same. */
    @Test
    void whatIsSentAgainDoesNotGoOutAllAtOnce() {
        long back = net.scheduler.now() + 120_000;
        fails = p -> net.scheduler.now() < back;
        Sending s = new Sending();
        CompletableFuture<MailClient.SendResult> f = send(s);
        assertTrue(s.total() > 12, "" + s.total());
        net.scheduler.advance(30_000);
        assertEquals(0, s.stored());
        most = 0;
        net.await(f);
        assertEquals(s.total(), s.stored());
        assertTrue(most <= Lanes.FIRST, "" + most);
    }

    /** One part that cannot be stored makes the mail fail, for that reason, and the others are not tried for longer. */
    @Test
    void whenOnePartFailsTheRestStops() {
        DataPacket[] bad = new DataPacket[1];
        fails = p -> {
            if (bad[0] == null && p instanceof EmailPacket) {
                bad[0] = p;
            }
            return p == bad[0];
        };
        CompletableFuture<MailClient.SendResult> f = send(new Sending());
        Throwable t = net.failure(f);
        assertTrue(t.getMessage().contains("store failed after 7 attempts"), "" + t);
        int n = stores;
        net.scheduler.advance(3_600_000);
        assertEquals(n, stores);
        assertEquals(0, running);
        net.await(send(new Sending())); // the next one is not stopped by it
    }

    @Test
    void aStoppedMailStoresNothingMore() {
        fails = p -> true;
        Sending s = new Sending();
        CompletableFuture<MailClient.SendResult> f = send(s);
        net.scheduler.advance(90_000); // some wait to be tried again, some for a lane
        assertFalse(f.isDone());
        s.cancel();
        net.scheduler.advance(10_000);
        int n = stores;
        net.scheduler.advance(3_600_000);
        assertEquals(n, stores);
        assertEquals("cancelled", net.failure(f).getMessage());
    }

    /** What is still to be fetched when the store is locked could not be opened. */
    @Test
    void afterTheLockNothingMoreIsFetched() throws Exception {
        int[] fetched = {0};
        MailClient c = net.client(tmp.resolve("c"), new HostileNodesTest.Net(net.nodes.get(2)) {
            @Override
            public CompletableFuture<DhtNode.Located<EmailPacket>> retrieveEmailAt(i2p.tegami.protocol.Bytes32 key) {
                fetched[0]++;
                CompletableFuture<Void> later = new CompletableFuture<>();
                net.scheduler.schedule(5000, () -> later.complete(null));
                return later.thenCompose(v -> super.retrieveEmailAt(key));
            }
        });
        bob = c.createIdentity("Carol");
        net.await(c.publishBundle(bob));
        net.await(send(new Sending()));
        CompletableFuture<?> poll = c.poll(bob);
        net.scheduler.advance(3000);
        int n = fetched[0];
        assertTrue(n > 0 && n <= Lanes.FIRST, "" + n);
        c.close();
        net.scheduler.advance(600_000);
        assertEquals(n, fetched[0]);
        assertTrue(poll.isCompletedExceptionally());
        assertTrue(c.publishBundle(bob).isCompletedExceptionally(), "its keys are erased");
    }
}
