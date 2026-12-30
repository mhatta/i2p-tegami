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

package i2p.tegami.daemon;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import i2p.tegami.crypto.XWing;
import i2p.tegami.dht.DhtConfig;
import i2p.tegami.dht.DhtNode;
import i2p.tegami.dht.MemoryPacketStore;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.Fragment;
import i2p.tegami.transport.Messenger;
import i2p.tegami.transport.RateLimits;
import i2p.tegami.transport.RealScheduler;
import i2p.tegami.transport.Transport;
import i2p.tegami.transport.i2cp.I2cpConfig;

/**
 * Losses when nodes leave (implementation plan, section 6: {@code
 * STORE_MIN_ACK} and dropping unresponsive nodes; target: nothing lost).
 *
 * <p>Starts {@code n} DHT nodes in this process, each with its own I2CP
 * session, spread over the given routers. They form a DHT of their own,
 * joined through the first node, so no test packet reaches production
 * nodes. Then: store {@code items} Email packets from random nodes, stop
 * {@code kill} nodes, run one replication pass on the rest, and fetch every
 * item from a node that joins only now.
 *
 * <p>Requests and timeouts are counted per step, so timeouts caused by the
 * stopped nodes (replication, retrieval) can be told from the others.
 */
final class DhtMeasurement {
    private static final ProtocolParams P = ProtocolParams.DEFAULT;

    private DhtMeasurement() {
    }

    private record Node(Transport transport, Messenger messenger, DhtNode dht) {
        void close() {
            dht.close();
            messenger.close();
            transport.close();
        }
    }

    /** Requests sent, timed out and rate-limited by all nodes so far, the stopped ones included. */
    private record Counts(long sent, long timeouts, long limited) {
        static Counts of(List<Node> everyone) {
            long sent = 0;
            long timeouts = 0;
            long limited = 0;
            for (Node x : everyone) {
                Messenger.Stats st = x.messenger().stats();
                sent += st.sent();
                timeouts += st.timeouts();
                limited += st.rateLimited();
            }
            return new Counts(sent, timeouts, limited);
        }

        Counts minus(Counts o) {
            return new Counts(sent - o.sent, timeouts - o.timeouts, limited - o.limited);
        }

        void raw(String step, RawLog raw) throws IOException {
            raw.row("requests_" + step, 0, 0, System.currentTimeMillis(), null, true,
                    "sent=" + sent + ";timeouts=" + timeouts + ";limited=" + limited);
        }

        List<Object> row(String step) {
            return List.of(step, Long.toString(sent), timeouts + " (" + Report.percent(timeouts, sent) + ")",
                    Long.toString(limited));
        }
    }

    static <T> T await(CompletableFuture<T> f, long minutes) throws Exception {
        return f.get(minutes, TimeUnit.MINUTES);
    }

    static void run(List<I2cpConfig> routers, int n, int items, int kill, DhtConfig config, Report out, RawLog raw)
            throws Exception {
        SecureRandom r = new SecureRandom();
        Random pick = new Random(r.nextLong());
        Path dir = Files.createTempDirectory("tegami-measure");
        RealScheduler s = new RealScheduler(8);
        List<Node> nodes = new ArrayList<>();
        List<Node> everyone = new ArrayList<>();
        List<Long> joins = new ArrayList<>();
        try {
            for (int i = 0; i < n; i++) {
                nodes.add(open(routers.get(i % routers.size()), dir, "node" + i, s, r, config));
            }
            everyone.addAll(nodes);
            Counts c0 = Counts.of(everyone);
            I2PDestination first = nodes.get(0).dht().localDestination();
            for (int i = 1; i < n; i++) {
                long t = System.currentTimeMillis();
                int size = 0;
                for (int attempt = 0; attempt < 5 && size == 0; attempt++) {
                    size = await(nodes.get(i).dht().bootstrap(List.of(first)), 10);
                }
                joins.add(System.currentTimeMillis() - t);
                raw.row("join", i, 0, t, joins.get(joins.size() - 1), size > 0, "peers=" + size);
            }
            await(nodes.get(0).dht().bootstrap(List.of(nodes.get(1).dht().localDestination())), 10);
            Counts c1 = Counts.of(everyone);
            c1.minus(c0).raw("join", raw);

            byte[] kem = XWing.generateKeyPair(r).publicKey();
            List<Bytes32> keys = new ArrayList<>();
            List<Long> storeTimes = new ArrayList<>();
            List<Long> storeAllTimes = new ArrayList<>();
            List<Long> acks = new ArrayList<>();
            int ok = 0;
            for (int i = 0; i < items; i++) {
                Fragment f = new Fragment(Bytes32.random(r), Bytes32.random(r), 1, 2, null, 0,
                        Sessions.random(r, 1000));
                EmailPacket e = EmailPacket.seal(f, kem, P, r).withWork(Protocol.POW_FLOOR);
                keys.add(e.key());
                long t = System.currentTimeMillis();
                DhtNode.StoreProgress progress = nodes.get(pick.nextInt(n)).dht().storeTracked(e);
                DhtNode.StoreResult res = await(progress.enough(), 30);
                storeTimes.add(System.currentTimeMillis() - t);
                ok += res.ok() ? 1 : 0;
                raw.row("store", i, P.emailSize(), t, storeTimes.get(i), res.ok(), "");
                acks.add((long) await(progress.all(), 30).acks());
                storeAllTimes.add(System.currentTimeMillis() - t);
                raw.row("store_all", i, P.emailSize(), t, storeAllTimes.get(i), res.ok(), "acks=" + acks.get(i));
            }
            Counts c2 = Counts.of(everyone);
            c2.minus(c1).raw("store", raw);

            List<Node> alive = new ArrayList<>(nodes.subList(1, n));
            Collections.shuffle(alive, pick);
            for (Node gone : alive.subList(0, Math.min(kill, alive.size()))) {
                gone.close();
                nodes.remove(gone);
            }
            long t0 = System.currentTimeMillis();
            List<CompletableFuture<?>> passes = new ArrayList<>();
            for (Node x : nodes) {
                passes.add(x.dht().replicateNow());
            }
            await(CompletableFuture.allOf(passes.toArray(new CompletableFuture<?>[0])), 120);
            long replication = System.currentTimeMillis() - t0;
            Counts c3 = Counts.of(everyone);
            raw.row("replication", 0, 0, t0, replication, true, "");
            c3.minus(c2).raw("replication", raw);

            Node reader = open(routers.get(0), dir, "reader", s, r, config);
            nodes.add(reader);
            everyone.add(reader);
            await(reader.dht().bootstrap(List.of(first)), 10);
            int found = 0;
            List<Long> fetchTimes = new ArrayList<>();
            for (Bytes32 k : keys) {
                long t = System.currentTimeMillis();
                Optional<EmailPacket> got = await(reader.dht().retrieveEmail(k), 30);
                fetchTimes.add(System.currentTimeMillis() - t);
                found += got.isPresent() ? 1 : 0;
                raw.row("retrieve", fetchTimes.size() - 1, P.emailSize(), t, fetchTimes.get(fetchTimes.size() - 1),
                        got.isPresent(), "");
            }
            Counts c4 = Counts.of(everyone);
            c4.minus(c3).raw("retrieve", raw);
            out.heading("DHT over I2P: storing, losing nodes, retrieving");
            out.line(n + " nodes on " + routers.size() + " router(s), " + items + " Email packets; then "
                    + kill + " nodes stopped, one replication pass, and a new node fetches everything. findTimeout "
                    + config.findTimeout().toSeconds() + " s.");
            out.line("");
            out.table(List.of("step", "result", "median", "95th percentile"), List.of(
                    List.of("join (lookup of own ID)", (n - 1) + " nodes", Report.seconds(Report.percentile(joins, 50)),
                            Report.seconds(Report.percentile(joins, 95))),
                    List.of("store (STORE_MIN_ACK = 3)", ok + " of " + items + " succeeded",
                            Report.seconds(Report.percentile(storeTimes, 50)),
                            Report.seconds(Report.percentile(storeTimes, 95))),
                    List.of("store, until all k nodes answered", "",
                            Report.seconds(Report.percentile(storeAllTimes, 50)),
                            Report.seconds(Report.percentile(storeAllTimes, 95))),
                    List.of("acknowledgements per store", "min " + Report.percentile(acks, 0) + ", max "
                            + Report.percentile(acks, 100), Report.percentile(acks, 50), Report.percentile(acks, 5)
                            + " (5th)"),
                    List.of("replication pass", Report.seconds(replication), "", ""),
                    List.of("retrieve after the losses", found + " of " + items + " found (" + (items - found)
                            + " lost)", Report.seconds(Report.percentile(fetchTimes, 50)),
                            Report.seconds(Report.percentile(fetchTimes, 95)))));
            out.line("");
            out.line("Requests per step (a timeout is the full request timeout, "
                    + Messenger.DEFAULT_TIMEOUT.toSeconds() + " s; the nodes were stopped after the store step):");
            out.line("");
            out.table(List.of("step", "requests", "timed out", "rate-limited"), List.of(
                    c1.minus(c0).row("join"),
                    c2.minus(c1).row("store"),
                    c3.minus(c2).row("replication"),
                    c4.minus(c3).row("retrieve"),
                    c4.minus(c0).row("total")));
            out.line("Target (implementation plan): nothing lost.");
        } finally {
            for (Node x : nodes) { // the stopped ones are closed already
                x.close();
            }
            s.close();
        }
    }

    private static Node open(I2cpConfig c, Path dir, String name, RealScheduler s, SecureRandom r,
            DhtConfig config) throws Exception {
        Transport t = Sessions.open(c, dir, name);
        Messenger m = new Messenger(t, s, P, r, RateLimits.DEFAULT, Messenger.DEFAULT_TIMEOUT,
                Messenger.DEFAULT_MAX_PENDING);
        DhtNode d = new DhtNode(m, s, new MemoryPacketStore(), config, P, new Random(r.nextLong()),
                () -> null);
        return new Node(t, m, d);
    }
}
