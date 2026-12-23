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
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Supplier;

import i2p.tegami.dht.BuiltinNodes;
import i2p.tegami.dht.DhtConfig;
import i2p.tegami.dht.DhtNode;
import i2p.tegami.dht.FilePacketStore;
import i2p.tegami.dht.Peer;
import i2p.tegami.dht.RelayKeys;
import i2p.tegami.dht.Relays;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.transport.Messenger;
import i2p.tegami.transport.RateLimits;
import i2p.tegami.transport.RealScheduler;
import i2p.tegami.transport.Scheduler;
import i2p.tegami.transport.Transport;
import i2p.tegami.transport.TransportException;
import i2p.tegami.transport.i2cp.I2cpTransport;

/**
 * A headless DHT node, as run by built-in nodes (implementation plan, M5).
 *
 * <pre>
 * data.dir/node.key          the I2P destination's private keys (mode 0600)
 * data.dir/destination.txt   this node's destination, for a built-in nodes list
 * data.dir/dht/              the DHT store ({@link FilePacketStore})
 * data.dir/peers.txt         peers seen, to rejoin after a restart
 * </pre>
 *
 * On start the node joins through the built-in nodes and the peers it saved
 * last time; Bote kept such a peers file as well. The peer list is saved
 * every 10 minutes and on shutdown.
 */
public final class NodeDaemon implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(NodeDaemon.class.getName());
    static final String VERSION = NodeDaemon.class.getPackage().getImplementationVersion() == null ? "dev"
            : NodeDaemon.class.getPackage().getImplementationVersion();
    static final long SAVE_PEERS_MS = 10 * 60_000L;
    /** While the routing table is empty, the node tries to join again this often. */
    static final long REJOIN_MS = 2 * 60_000L;
    /** How often the node logs its routing table and request counts. */
    static final long STATS_MS = 5 * 60_000L;

    private final NodeConfig config;
    private final Scheduler scheduler;
    private final Transport transport;
    private final Messenger messenger;
    private final DhtNode dht;
    private final AdminServer admin;
    private final long started;
    private final Scheduler.Cancellable[] saver = new Scheduler.Cancellable[1];
    private final Scheduler.Cancellable[] rejoiner = new Scheduler.Cancellable[1];
    private final Scheduler.Cancellable[] stats = new Scheduler.Cancellable[1];
    private Messenger.Stats lastStats;
    private volatile boolean closed;

    /**
     * A node on an open transport; {@link #run} starts it. {@link #close}
     * closes the transport, and the scheduler if it is a {@link RealScheduler}.
     */
    public NodeDaemon(NodeConfig config, Scheduler scheduler, Transport transport, ProtocolParams params)
            throws IOException {
        this.config = config;
        this.scheduler = scheduler;
        this.transport = transport;
        this.started = scheduler.now();
        Files.createDirectories(config.dataDir());
        Files.writeString(config.dataDir().resolve("destination.txt"),
                BuiltinNodes.encode(transport.localDestination()) + "\n", StandardCharsets.US_ASCII);
        this.messenger = new Messenger(transport, scheduler, params, new SecureRandom(), RateLimits.DEFAULT,
                Messenger.DEFAULT_TIMEOUT, Messenger.DEFAULT_MAX_PENDING);
        messenger.setSendRate(config.sendRateKiB() * 1024L);
        this.dht = new DhtNode(messenger, scheduler, FilePacketStore.open(config.dataDir().resolve("dht"), params),
                DhtConfig.DEFAULT, params, new Random(new SecureRandom().nextLong()), () -> null);
        this.admin = config.adminPort() == 0 ? null : new AdminServer(config.adminPort(), routes());
        // every node relays for others (M7): the more relays, the less any one of them sees
        byte[] seed = transport.signingSeed();
        if (seed != null) {
            dht.enableRelaying(RelayKeys.load(config.dataDir().resolve("relay.keys"), transport.localDestination(),
                    seed, new SecureRandom()));
        }
        this.relays = new Relays(dht, Relays.Settings.DEFAULT, new SecureRandom());
    }

    private final Relays relays;

    /** The relays this node knows, for its own mail (M7); their records are refreshed every ten minutes. */
    public Relays relays() {
        return relays;
    }

    static final long RELAY_REFRESH_MS = 600_000;
    private final Scheduler.Cancellable[] relayRefresh = new Scheduler.Cancellable[1];

    private void scheduleRelayRefresh(long delay) {
        relayRefresh[0] = scheduler.schedule(delay, () -> {
            relays.refresh();
            scheduleRelayRefresh(RELAY_REFRESH_MS);
        });
    }

    /** Opens the I2CP session and starts the node. */
    public static NodeDaemon start(NodeConfig config) throws IOException, TransportException {
        Files.createDirectories(config.dataDir());
        if (config.adminPort() != 0) {
            AdminServer.checkFree(config.adminPort());
        }
        Transport t = I2cpTransport.open(config.i2cp(), config.dataDir().resolve("node.key"));
        NodeDaemon d;
        try {
            d = new NodeDaemon(config, new RealScheduler(4), t, ProtocolParams.DEFAULT);
        } catch (IOException | RuntimeException e) {
            t.close();
            throw e;
        }
        d.run();
        return d;
    }

    /**
     * Joins the network and starts maintenance. A join can fail (a router not
     * yet integrated, a lost first contact; m5.md): while the routing table
     * stays empty, the node tries again every two minutes.
     */
    public void run() throws IOException {
        join();
        dht.start();
        scheduleSave();
        scheduleRejoin();
        scheduleStats();
        scheduleRelayRefresh(60_000);
    }

    /** Logs the routing table and the requests of the last interval, to see a node's health in its log. */
    private void scheduleStats() {
        stats[0] = scheduler.schedule(STATS_MS, () -> {
            if (closed) {
                return;
            }
            Messenger.Stats now = messenger.stats();
            Messenger.Stats was = lastStats;
            lastStats = now;
            long sent = now.sent() - (was == null ? 0 : was.sent());
            long timeouts = now.timeouts() - (was == null ? 0 : was.timeouts());
            long limited = now.rateLimited() - (was == null ? 0 : was.rateLimited());
            LOG.log(System.Logger.Level.INFO, "routing table " + dht.routingTable().size() + " peers; last "
                    + STATS_MS / 60_000 + " min: " + sent + " requests and answers sent, " + timeouts
                    + " timed out, " + limited + " refused by our rate limit");
            scheduleStats();
        });
    }

    private void join() throws IOException {
        List<I2PDestination> seeds = seeds();
        LOG.log(System.Logger.Level.INFO, "joining through " + seeds.size() + " known nodes");
        dht.bootstrap(seeds).whenComplete((n, e) -> LOG.log(System.Logger.Level.INFO,
                e == null ? "joined; routing table has " + n + " peers" : "joining failed: " + e));
    }

    private void scheduleRejoin() {
        rejoiner[0] = scheduler.schedule(REJOIN_MS, () -> {
            if (closed) {
                return;
            }
            if (dht.routingTable().size() == 0) {
                try {
                    join();
                } catch (IOException e) {
                    LOG.log(System.Logger.Level.WARNING, "cannot read the known nodes: " + e.getMessage());
                }
            }
            scheduleRejoin();
        });
    }

    /** The built-in nodes and the peers saved last time, without this node. */
    List<I2PDestination> seeds() throws IOException {
        Set<I2PDestination> out = new LinkedHashSet<>();
        if (Files.exists(config.builtinNodes())) {
            try (Reader r = Files.newBufferedReader(config.builtinNodes(), StandardCharsets.US_ASCII)) {
                out.addAll(BuiltinNodes.read(r));
            }
        } else {
            LOG.log(System.Logger.Level.WARNING, "no built-in nodes file at " + config.builtinNodes());
        }
        Path peers = config.dataDir().resolve("peers.txt");
        if (Files.exists(peers)) {
            try {
                out.addAll(BuiltinNodes.read(new StringReader(Files.readString(peers, StandardCharsets.US_ASCII))));
            } catch (IOException e) {
                LOG.log(System.Logger.Level.WARNING, "ignoring unreadable " + peers + ": " + e.getMessage());
            }
        }
        out.remove(transport.localDestination());
        return new ArrayList<>(out);
    }

    private void scheduleSave() {
        saver[0] = scheduler.schedule(SAVE_PEERS_MS, () -> {
            savePeers();
            if (!closed) {
                scheduleSave();
            }
        });
    }

    /** Writes the peers of the routing table, most recently seen first. */
    void savePeers() {
        StringBuilder b = new StringBuilder("# peers seen by this node; rewritten every 10 minutes\n");
        for (I2PDestination d : dht.routingTable().reachable(Integer.MAX_VALUE, scheduler.now())) {
            b.append(BuiltinNodes.encode(d)).append('\n');
        }
        Path f = config.dataDir().resolve("peers.txt");
        try {
            Path tmp = f.resolveSibling("peers.txt.tmp");
            Files.writeString(tmp, b, StandardCharsets.US_ASCII);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOG.log(System.Logger.Level.WARNING, "cannot save peers: " + e.getMessage());
        }
    }

    public DhtNode dht() {
        return dht;
    }

    public I2PDestination destination() {
        return transport.localDestination();
    }

    int adminPort() {
        return admin == null ? 0 : admin.port();
    }

    private Map<String, Supplier<String>> routes() {
        Map<String, Supplier<String>> r = new LinkedHashMap<>();
        r.put("/status", () -> Json.of(status()));
        r.put("/peers", () -> Json.of(peers()));
        return r;
    }

    Map<String, Object> status() {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("version", VERSION);
        s.put("destination", transport.localDestination().b32());
        s.put("uptimeSeconds", (scheduler.now() - started) / 1000);
        s.put("routingTable", dht.routingTable().size());
        s.put("relaying", dht.relaying());
        s.put("relaysKnown", relays.known());
        int[] c = dht.storage().counts();
        Map<String, Object> st = new LinkedHashMap<>();
        st.put("emailPackets", c[0]);
        st.put("indexEntries", c[1]);
        st.put("keyBundles", c[2]);
        st.put("deletionRecords", c[3]);
        s.put("storage", st);
        Messenger.Stats m = messenger.stats();
        Map<String, Object> ms = new LinkedHashMap<>();
        ms.put("sent", m.sent());
        ms.put("received", m.received());
        ms.put("malformed", m.malformed());
        ms.put("unmatched", m.unmatched());
        ms.put("timeouts", m.timeouts());
        ms.put("rateLimited", m.rateLimited());
        ms.put("pending", m.pending());
        s.put("messages", ms);
        return s;
    }

    List<Object> peers() {
        List<Object> out = new ArrayList<>();
        long now = scheduler.now();
        for (Peer p : dht.routingTable().peers()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("destination", p.destination().b32());
            m.put("lastSeenSecondsAgo", (now - p.lastSeen()) / 1000);
            m.put("failures", p.failures());
            m.put("locked", p.isLocked(now));
            out.add(m);
        }
        return out;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (saver[0] != null) {
            saver[0].cancel();
        }
        if (rejoiner[0] != null) {
            rejoiner[0].cancel();
        }
        if (stats[0] != null) {
            stats[0].cancel();
        }
        if (relayRefresh[0] != null) {
            relayRefresh[0].cancel();
        }
        // each step on its own: whatever fails, the I2CP session is closed,
        // or it would stay in the router (and in its local tunnels) for good
        quietly("saving the peers", this::savePeers);
        if (admin != null) {
            quietly("closing the admin interface", admin::close);
        }
        quietly("closing the DHT node", dht::close);
        quietly("closing the messenger", messenger::close);
        quietly("closing the I2CP session", transport::close);
        if (scheduler instanceof RealScheduler r) {
            quietly("stopping the scheduler", r::close);
        }
    }

    private static void quietly(String what, Runnable step) {
        try {
            step.run();
        } catch (RuntimeException | LinkageError e) {
            LOG.log(System.Logger.Level.WARNING, "error " + what, e);
        }
    }
}
