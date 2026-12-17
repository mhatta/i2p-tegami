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

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.transport.i2cp.I2cpConfig;
import i2p.tegami.transport.i2cp.I2cpTransport;

/**
 * The transport contract over a real I2P router (Java I2P or i2pd), through
 * I2CP and Datagram2. Runs only when a router is given:
 *
 * <pre>
 * TEGAMI_I2CP=127.0.0.1:7654 ./gradlew :tegami-transport:test
 * </pre>
 *
 * <p>All three nodes use the router at {@code TEGAMI_I2CP}, with zero-hop
 * tunnels. With {@code TEGAMI_I2CP_B} set, the second node uses that router
 * instead and normal tunnels, so the datagrams cross the I2P network.
 *
 * <p>The three destinations are opened once and shared by all tests, and every
 * pair first exchanges a few datagrams until they get through ("warm-up").
 * The tests then check our behaviour, not the router's first-contact
 * behaviour, which differs between routers:
 * <ul>
 * <li>Java I2P delivers between its own destinations directly. i2pd always
 * looks lease sets up from floodfills, even for its own destinations, so
 * with i2pd the first datagram to a fresh destination needs the I2P network
 * and may fail while the lease set is not yet published.</li>
 * <li>i2pd accepts at most one new ECIES session per destination every
 * 200 ms (all senders together) and drops the rest, so a burst from a
 * sender it has no session with loses all but the first datagram.</li>
 * </ul>
 */
@EnabledIfEnvironmentVariable(named = "TEGAMI_I2CP", matches = ".+")
class I2cpTransportContractTest extends TransportContractTest {
    static final Map<String, String> ZERO_HOP = Map.of(
            "inbound.length", "0", "outbound.length", "0",
            "inbound.quantity", "1", "outbound.quantity", "1");

    /** Warm-up payloads; not Tegami packets. */
    private static final byte[] WARM = {'T', 'G', 'w', 'a', 'r', 'm'};
    private static final byte PING = 1;
    private static final byte PONG = 2;
    private static final long WARM_UP_DEADLINE_MS = TimeUnit.MINUTES.toMillis(10);
    private static final long WARM_UP_RESEND_MS = 15_000;

    private static Transport[] shared;

    @Override
    Harness open() throws Exception {
        Transport[] nodes = nodes();
        RealScheduler s = new RealScheduler(4);
        return new Harness() {
            @Override
            public Transport node(int i) {
                return nodes[i];
            }

            @Override
            public Scheduler scheduler() {
                return s;
            }

            @Override
            public <T> T await(CompletableFuture<T> f, long maxMillis) throws Exception {
                return f.get(maxMillis, TimeUnit.MILLISECONDS);
            }

            @Override
            public void settle(long millis) throws InterruptedException {
                Thread.sleep(millis);
            }

            @Override
            public void close() {
                for (Transport t : nodes) {
                    t.setHandler((from, payload) -> { });
                }
                s.close();
            }
        };
    }

    @AfterAll
    static synchronized void closeNodes() {
        if (shared != null) {
            for (Transport t : shared) {
                t.close();
            }
            shared = null;
        }
    }

    private static synchronized Transport[] nodes() throws Exception {
        if (shared == null) {
            String b = System.getenv("TEGAMI_I2CP_B");
            boolean oneRouter = b == null || b.isEmpty();
            I2cpConfig a = I2cpConfig.parse(System.getenv("TEGAMI_I2CP"));
            if (oneRouter) {
                a = new I2cpConfig(a.host(), a.port(), ZERO_HOP);
            }
            I2cpConfig cb = oneRouter ? a : I2cpConfig.parse(b);
            Path dir = Files.createTempDirectory("tegami-i2cp");
            Transport[] nodes = {
                I2cpTransport.open(a, dir.resolve("a.dat")),
                I2cpTransport.open(cb, dir.resolve("b.dat")),
                I2cpTransport.open(a, dir.resolve("c.dat"))};
            try {
                warmUp(nodes);
            } catch (Exception e) {
                for (Transport t : nodes) {
                    t.close();
                }
                throw e;
            }
            shared = nodes;
        }
        return shared;
    }

    /**
     * Makes every pair exchange ping/pong in both directions, resending until
     * an answer comes. Afterwards each router knows the other lease sets and
     * has established sessions between all pairs.
     */
    private static void warmUp(Transport[] nodes) throws Exception {
        long start = System.nanoTime();
        Map<Integer, CompletableFuture<Void>> pongs = new ConcurrentHashMap<>();
        ExecutorService replies = Executors.newSingleThreadExecutor();
        int resends = 0;
        try {
            for (Transport node : nodes) {
                node.setHandler((from, payload) -> {
                    if (payload.length != WARM.length + 5
                            || !Arrays.equals(payload, 0, WARM.length, WARM, 0, WARM.length)) {
                        return;
                    }
                    int seq = ByteBuffer.wrap(payload, WARM.length + 1, 4).getInt();
                    if (payload[WARM.length] == PING) {
                        replies.execute(() -> {
                            try {
                                node.send(from, warm(PONG, seq));
                            } catch (TransportException e) {
                                // the pinging side resends
                            }
                        });
                    } else {
                        CompletableFuture<Void> f = pongs.get(seq);
                        if (f != null) {
                            f.complete(null);
                        }
                    }
                });
            }
            int seq = 0;
            long deadline = System.currentTimeMillis() + WARM_UP_DEADLINE_MS;
            for (int i = 0; i < nodes.length; i++) {
                for (int j = i + 1; j < nodes.length; j++) {
                    // i->j, j->i, i->j: past the new-session handshake both ways
                    int[][] rounds = {{i, j}, {j, i}, {i, j}};
                    for (int[] r : rounds) {
                        resends += ping(nodes[r[0]], nodes[r[1]].localDestination(), seq++, pongs, deadline);
                    }
                }
            }
        } finally {
            for (Transport node : nodes) {
                node.setHandler((from, payload) -> { });
            }
            replies.shutdown();
        }
        if (resends > 0) {
            // let late duplicates of resent pings drain before the tests count datagrams
            Thread.sleep(WARM_UP_RESEND_MS);
        }
        System.out.printf("I2CP warm-up: %d s, %d resends%n",
                TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start), resends);
    }

    private static int ping(Transport from, I2PDestination to, int seq,
            Map<Integer, CompletableFuture<Void>> pongs, long deadline) throws Exception {
        CompletableFuture<Void> pong = new CompletableFuture<>();
        pongs.put(seq, pong);
        int resends = -1;
        while (true) {
            resends++;
            from.send(to, warm(PING, seq));
            try {
                pong.get(WARM_UP_RESEND_MS, TimeUnit.MILLISECONDS);
                return resends;
            } catch (TimeoutException e) {
                if (System.currentTimeMillis() > deadline) {
                    throw new TimeoutException("I2CP warm-up: no answer from " + to.b32());
                }
            }
        }
    }

    private static byte[] warm(byte type, int seq) {
        return ByteBuffer.allocate(WARM.length + 5).put(WARM).put(type).putInt(seq).array();
    }
}
