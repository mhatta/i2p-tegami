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

package i2p.tegami.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import org.junit.jupiter.api.Test;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.comm.PeerListRequest;
import i2p.tegami.protocol.comm.Response;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.transport.sim.NetworkConditions;
import i2p.tegami.transport.sim.SimNetwork;

class MessengerTest {
    static final SecureRandom R = new SecureRandom();
    final VirtualScheduler s = new VirtualScheduler(1_797_400_000_000L);
    final SimNetwork net = new SimNetwork(s, NetworkConditions.PERFECT, 5);

    Messenger m(RateLimits l, int maxPending) {
        return new Messenger(net.addNode(), s, ProtocolParams.DEFAULT, R, l, Messenger.DEFAULT_TIMEOUT, maxPending);
    }

    @Test
    void timeoutIsThirtySecondsByDefault() {
        Messenger a = m(RateLimits.UNLIMITED, 10);
        Messenger b = m(RateLimits.UNLIMITED, 10);
        CompletableFuture<Response> f = a.request(b.localDestination(), PeerListRequest::new);
        s.advance(29_999);
        assertTrue(!f.isDone());
        s.advance(1);
        assertTrue(f.isCompletedExceptionally());
    }

    @Test
    void handlerFailureGivesStatus1() throws Exception {
        Messenger a = m(RateLimits.UNLIMITED, 10);
        Messenger b = m(RateLimits.UNLIMITED, 10);
        b.setRequestHandler((from, req) -> {
            throw new IllegalStateException("boom");
        });
        CompletableFuture<Response> f = a.request(b.localDestination(), PeerListRequest::new);
        s.runUntil(f::isDone, 1000);
        assertEquals(Status.GENERAL_ERROR, f.get().status());
    }

    /** Spec 8.2: S whose DATA is not a storable packet gets status 3; no readable header, no answer. */
    @Test
    void malformedRequestGetsStatus3() throws Exception {
        Messenger b = m(RateLimits.UNLIMITED, 10);
        b.setRequestHandler((from, req) -> Reply.of(Status.SUCCESS));
        Transport raw = net.addNode();
        java.util.List<byte[]> answers = new java.util.ArrayList<>();
        raw.setHandler((from, payload) -> answers.add(payload));
        Bytes32 cid = Bytes32.random(R);
        // S carrying a 3-byte "E" packet: the header is fine, the body is not
        byte[] s3 = new i2p.tegami.protocol.ByteWriter().bytes(i2p.tegami.protocol.comm.CommPacket.PREFIX)
                .u8('S').u8(1).bytes32(cid).u32(3).u8('E').u8(1).u8(0).toByteArray();
        raw.send(b.localDestination(), s3);
        raw.send(b.localDestination(), new byte[] {1, 2, 3});
        s.runAll(1000);
        assertEquals(1, answers.size());
        Response r = (Response) i2p.tegami.protocol.comm.CommPackets.decode(answers.get(0), ProtocolParams.DEFAULT);
        assertEquals(Status.INVALID_PACKET, r.status());
        assertEquals(cid, r.cid());
        assertEquals(2, b.stats().malformed());
    }

    @Test
    void nullReplySendsNothing() {
        Messenger a = m(RateLimits.UNLIMITED, 10);
        Messenger b = m(RateLimits.UNLIMITED, 10);
        b.setRequestHandler((from, req) -> null);
        CompletableFuture<Response> f = a.request(b.localDestination(), PeerListRequest::new);
        s.advance(31_000);
        assertTrue(f.isCompletedExceptionally());
    }

    @Test
    void pendingLimitAndClose() {
        Messenger a = m(RateLimits.UNLIMITED, 2);
        Messenger b = m(RateLimits.UNLIMITED, 2);
        CompletableFuture<Response> f1 = a.request(b.localDestination(), PeerListRequest::new);
        CompletableFuture<Response> f2 = a.request(b.localDestination(), PeerListRequest::new);
        CompletableFuture<Response> f3 = a.request(b.localDestination(), PeerListRequest::new);
        ExecutionException e = assertThrows(ExecutionException.class, f3::get);
        assertInstanceOf(TransportException.class, e.getCause());
        a.close();
        assertTrue(f1.isCompletedExceptionally() && f2.isCompletedExceptionally());
        assertEquals(0, a.stats().pending());
        CompletableFuture<Response> f4 = a.request(b.localDestination(), PeerListRequest::new);
        assertTrue(f4.isCompletedExceptionally());
    }

    @Test
    void builderMustUseTheGivenCid() {
        Messenger a = m(RateLimits.UNLIMITED, 10);
        Messenger b = m(RateLimits.UNLIMITED, 10);
        assertThrows(IllegalArgumentException.class,
                () -> a.request(b.localDestination(), cid -> new PeerListRequest(Bytes32.ZERO)));
        assertThrows(IllegalArgumentException.class,
                () -> a.request(b.localDestination(), cid -> Response.of(cid, Status.SUCCESS)));
    }

    @Test
    void cidsAreFreshAndRandom() {
        Messenger a = m(RateLimits.UNLIMITED, 10);
        java.util.Set<Bytes32> seen = new java.util.HashSet<>();
        for (int i = 0; i < 1000; i++) {
            assertTrue(seen.add(a.newCid()));
        }
    }

    @Test
    void rateLimiterRefillsAndForgets() {
        RateLimiter l = new RateLimiter(new RateLimits(2, 1.0, 3));
        var d = TransportContractTest.someDestination();
        long t = 0;
        assertEquals(RateLimiter.Decision.ALLOW, l.check(d, t));
        assertEquals(RateLimiter.Decision.ALLOW, l.check(d, t));
        assertEquals(RateLimiter.Decision.REFUSE_AND_NOTIFY, l.check(d, t));
        assertEquals(RateLimiter.Decision.REFUSE, l.check(d, t + 500));
        assertEquals(RateLimiter.Decision.ALLOW, l.check(d, t + 1000), "one token after one second");
        assertEquals(RateLimiter.Decision.REFUSE_AND_NOTIFY, l.check(d, t + 1000));
        var e = TransportContractTest.someDestination();
        var f = TransportContractTest.someDestination();
        assertEquals(RateLimiter.Decision.ALLOW, l.check(e, t + 1000));
        assertEquals(RateLimiter.Decision.ALLOW, l.check(f, t + 1000));
        assertEquals(3, l.trackedSenders());
        // the table is full of senders still paying back: newcomers share one bucket (2 tokens)
        int allowed = 0;
        for (int i = 0; i < 10; i++) {
            if (l.check(TransportContractTest.someDestination(), t + 1000) == RateLimiter.Decision.ALLOW) {
                allowed++;
            }
        }
        assertEquals(2, allowed, "a crowd of new destinations gets no more than one sender");
        assertEquals(3, l.trackedSenders());
        assertEquals(RateLimiter.Decision.REFUSE, l.check(d, t + 1000), "d is not forgotten while it owes");
        // once the eldest has rested, it makes room
        assertEquals(RateLimiter.Decision.ALLOW, l.check(TransportContractTest.someDestination(), t + 60_000));
        assertEquals(3, l.trackedSenders());
        assertEquals(RateLimiter.Decision.ALLOW, new RateLimiter(RateLimits.UNLIMITED).check(d, 0));
    }

    @Test
    void transportUsesTheSchedulerThread() {
        // Datagrams are handled only when the scheduler runs, never inside send().
        Messenger a = m(RateLimits.UNLIMITED, 10);
        Messenger b = m(RateLimits.UNLIMITED, 10);
        int[] handled = new int[1];
        b.setRequestHandler((from, req) -> {
            handled[0]++;
            return null;
        });
        a.request(b.localDestination(), PeerListRequest::new);
        assertEquals(0, handled[0]);
        s.advance(0);
        assertEquals(1, handled[0]);
        assertEquals(Duration.ofSeconds(30), Messenger.DEFAULT_TIMEOUT);
    }

    /** A request may be sent once more: one lost datagram then costs seconds, not the request. */
    @Test
    void anUnansweredRequestIsSentAgainIfAsked() throws Exception {
        Messenger a = m(RateLimits.UNLIMITED, 10);
        Messenger b = m(RateLimits.UNLIMITED, 10);
        java.util.List<Bytes32> seen = new java.util.ArrayList<>();
        int[] lose = {1};
        b.setRequestHandler((from, req) -> {
            seen.add(req.cid());
            return lose[0]-- > 0 ? null : Reply.of(Status.SUCCESS);
        });
        CompletableFuture<Response> f = a.request(b.localDestination(), PeerListRequest::new, 8_000);
        s.advance(7_999);
        assertEquals(1, seen.size());
        s.advance(1);
        assertEquals(Status.SUCCESS, f.get().status());
        assertEquals(2, seen.size());
        assertEquals(seen.get(0), seen.get(1), "the same datagram");

        assertTrue(a.request(b.localDestination(), PeerListRequest::new, 8_000).isDone() || s.runUntil(() -> seen.size() == 3, 10));
        s.advance(60_000);
        assertEquals(3, seen.size(), "not again once it was answered");

        lose[0] = 2;
        CompletableFuture<Response> g = a.request(b.localDestination(), PeerListRequest::new, 8_000);
        s.advance(29_999);
        assertTrue(!g.isDone());
        s.advance(1);
        assertTrue(g.isCompletedExceptionally(), "no longer than one that is sent once");
        assertEquals(5, seen.size());
    }
}
