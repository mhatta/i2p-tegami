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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.comm.PeerListRequest;
import i2p.tegami.protocol.comm.Response;
import i2p.tegami.transport.sim.NetworkConditions;
import i2p.tegami.transport.sim.SimNetwork;

class SendPacerTest {
    @Test
    void unlimitedNeverWaits() {
        SendPacer p = SendPacer.unlimited();
        for (int i = 0; i < 1000; i++) {
            assertEquals(0, p.reserve(16_000, 0));
        }
    }

    @Test
    void burstThenRate() {
        SendPacer p = new SendPacer(16_000);
        assertEquals(0, p.reserve(20_000, 1000), "the first datagram fits the burst (20 KiB)");
        // 480 bytes are left; 16,000 more put the bucket 15,520 bytes in debt
        assertEquals(970, p.reserve(16_000, 1000));
        // a second later the bucket has refilled 16,000 bytes
        assertEquals(0, p.reserve(1, 3000));
    }

    @Test
    void longRunAverageIsTheRate() {
        SendPacer p = new SendPacer(32_000);
        long now = 0;
        long bytes = 0;
        for (int i = 0; i < 500; i++) {
            now += p.reserve(8_234, now);
            bytes += 8_234;
        }
        double rate = (bytes - SendPacer.MIN_BURST - 32_000) * 1000.0 / now;
        assertTrue(Math.abs(rate - 32_000) < 1_000, "rate " + rate);
    }

    /** Requests to one peer wait for their turn here instead of being refused there. */
    @Test
    void requestsStayWithinThePeersLimit() {
        VirtualScheduler s = new VirtualScheduler(1_797_400_000_000L);
        SimNetwork net = new SimNetwork(s, NetworkConditions.I2P_LIKE, 6);
        SecureRandom r = new SecureRandom();
        Messenger a = new Messenger(net.addNode(), s, ProtocolParams.DEFAULT, r, RateLimits.DEFAULT);
        Messenger b = new Messenger(net.addNode(), s, ProtocolParams.DEFAULT, r, RateLimits.DEFAULT);
        b.setRequestHandler((from, req) -> i2p.tegami.transport.Reply.of(i2p.tegami.protocol.comm.Status.SUCCESS));
        List<CompletableFuture<Response>> fs = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            fs.add(a.request(b.localDestination(), PeerListRequest::new));
        }
        assertTrue(s.runUntil(() -> fs.stream().allMatch(CompletableFuture::isDone), 600_000));
        assertEquals(0, b.stats().rateLimited(), "nothing refused");
        long answered = fs.stream().filter(f -> !f.isCompletedExceptionally()).count();
        assertTrue(answered >= 300 * 0.85, "answered " + answered + " (I2P_LIKE loses 5 % each way)");
        // 30 at once, then 1.8 a second
        assertTrue(s.now() - 1_797_400_000_000L >= (300 - 30) / 1.8 * 1000, "took " + (s.now() - 1_797_400_000_000L));
    }

    /** A request's timeout starts when it leaves, not when it was queued. */
    @Test
    void messengerPacesAndTimesFromSending() {
        VirtualScheduler s = new VirtualScheduler(1_797_400_000_000L);
        SimNetwork net = new SimNetwork(s, NetworkConditions.PERFECT, 5);
        SecureRandom r = new SecureRandom();
        Messenger a = new Messenger(net.addNode(), s, ProtocolParams.DEFAULT, r, RateLimits.UNLIMITED);
        Messenger b = new Messenger(net.addNode(), s, ProtocolParams.DEFAULT, r, RateLimits.UNLIMITED);
        a.setSendRate(100); // bytes a second: the burst (20 KiB) is the limit here
        List<CompletableFuture<Response>> fs = new ArrayList<>();
        int size = new PeerListRequest(a.newCid()).encode().length;
        int n = SendPacer.MIN_BURST / size + 1; // the last one waits for the bucket
        for (int i = 0; i < n; i++) {
            fs.add(a.request(b.localDestination(), PeerListRequest::new));
        }
        assertEquals(n - 1, a.stats().sent());
        long wait = (long) Math.ceil((size - (SendPacer.MIN_BURST - (n - 1) * size)) * 1000.0 / 100);
        s.advance(wait - 1);
        assertEquals(n - 1, a.stats().sent());
        s.advance(1);
        assertEquals(n, a.stats().sent());
        s.advance(29_999);
        assertTrue(!fs.get(n - 1).isDone(), "its 30 s started when it was sent");
        s.advance(1);
        assertTrue(fs.get(n - 1).isCompletedExceptionally());
    }
}
