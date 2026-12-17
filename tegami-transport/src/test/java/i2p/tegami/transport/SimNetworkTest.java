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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.comm.PeerListRequest;
import i2p.tegami.protocol.comm.Response;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.transport.sim.NetworkConditions;
import i2p.tegami.transport.sim.SimNetwork;

class SimNetworkTest {
    static final long T0 = 1_797_400_000_000L;

    @Test
    void latencyAndLossFollowTheConditions() throws Exception {
        VirtualScheduler s = new VirtualScheduler(T0);
        SimNetwork net = new SimNetwork(s, new NetworkConditions(500, 3000, 0.1), 1);
        SimNetwork.SimTransport a = net.addNode();
        SimNetwork.SimTransport b = net.addNode();
        List<Long> arrivals = new ArrayList<>();
        b.setHandler((from, p) -> arrivals.add(s.now() - T0));
        for (int i = 0; i < 10_000; i++) {
            a.send(b.localDestination(), new byte[] {1});
        }
        s.runAll(10_000);
        double loss = 1 - arrivals.size() / 10_000.0;
        assertTrue(loss > 0.08 && loss < 0.12, "loss " + loss);
        assertTrue(arrivals.stream().allMatch(t -> t >= 500 && t <= 3000));
        assertEquals(arrivals.size(), net.delivered());
        assertEquals(10_000 - arrivals.size(), net.lost());
    }

    @Test
    void sameSeedSameRun() throws Exception {
        assertEquals(run(7), run(7));
        assertTrue(!run(7).equals(run(8)));
    }

    private static List<Long> run(long seed) throws Exception {
        VirtualScheduler s = new VirtualScheduler(T0);
        SimNetwork net = new SimNetwork(s, NetworkConditions.I2P_LIKE, seed);
        SimNetwork.SimTransport a = net.addNode();
        SimNetwork.SimTransport b = net.addNode();
        List<Long> out = new ArrayList<>();
        b.setHandler((from, p) -> out.add(s.now() * 1000 + p[0]));
        for (int i = 0; i < 100; i++) {
            a.send(b.localDestination(), new byte[] {(byte) i});
        }
        s.runAll(60_000);
        return out;
    }

    @Test
    void offlineNodesAndCutLinks() throws Exception {
        VirtualScheduler s = new VirtualScheduler(T0);
        SimNetwork net = new SimNetwork(s, NetworkConditions.PERFECT, 3);
        SimNetwork.SimTransport a = net.addNode();
        SimNetwork.SimTransport b = net.addNode();
        SimNetwork.SimTransport c = net.addNode();
        int[] got = new int[1];
        b.setHandler((from, p) -> got[0]++);
        b.setOnline(false);
        a.send(b.localDestination(), new byte[1]);
        s.runAll(1000);
        assertEquals(0, got[0]);
        b.setOnline(true);
        net.cut(a.localDestination(), b.localDestination());
        a.send(b.localDestination(), new byte[1]);
        c.send(b.localDestination(), new byte[1]);
        s.runAll(1000);
        assertEquals(1, got[0], "only c gets through");
        net.heal(a.localDestination(), b.localDestination());
        a.send(b.localDestination(), new byte[1]);
        s.runAll(1000);
        assertEquals(2, got[0]);
    }

    /** Many concurrent requests over a lossy network: every one ends, as a response or a timeout. */
    @Test
    void everyRequestEndsUnderLoss() {
        VirtualScheduler s = new VirtualScheduler(T0);
        SimNetwork net = new SimNetwork(s, NetworkConditions.I2P_LIKE, 11);
        java.security.SecureRandom r = new java.security.SecureRandom();
        Messenger a = new Messenger(net.addNode(), s, ProtocolParams.DEFAULT, r, RateLimits.UNLIMITED);
        Messenger b = new Messenger(net.addNode(), s, ProtocolParams.DEFAULT, r, RateLimits.UNLIMITED);
        b.setRequestHandler((from, req) -> Reply.of(Status.SUCCESS));
        List<CompletableFuture<Response>> fs = new ArrayList<>();
        for (int i = 0; i < 2000; i++) {
            fs.add(a.request(b.localDestination(), PeerListRequest::new));
        }
        s.runAll(Messenger.DEFAULT_TIMEOUT.toMillis() + 1);
        long ok = fs.stream().filter(f -> f.isDone() && !f.isCompletedExceptionally()).count();
        assertTrue(fs.stream().allMatch(CompletableFuture::isDone));
        // two independent 5 % losses: about 90 % succeed
        assertTrue(ok > 1700 && ok < 1900, "succeeded " + ok);
        assertEquals(2000 - ok, a.stats().timeouts());
        assertEquals(0, a.stats().pending());
    }

    /** A hundred days of virtual time run in moments. */
    @Test
    void longVirtualTime() {
        VirtualScheduler s = new VirtualScheduler(T0);
        int[] ticks = new int[1];
        Runnable[] tick = new Runnable[1];
        tick[0] = () -> {
            ticks[0]++;
            s.schedule(3_600_000, tick[0]);
        };
        s.schedule(3_600_000, tick[0]);
        s.advance(100L * 24 * 3_600_000);
        assertEquals(2400, ticks[0]);
        assertEquals(T0 + 100L * 24 * 3_600_000, s.now());
    }
}
