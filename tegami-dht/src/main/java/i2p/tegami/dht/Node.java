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

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.transport.Messenger;
import i2p.tegami.transport.RateLimits;
import i2p.tegami.transport.RealScheduler;
import i2p.tegami.transport.Scheduler;
import i2p.tegami.transport.Transport;

/**
 * A DHT node with its files and its upkeep: what the headless node, the
 * plugin and the Android app all run.
 *
 * <pre>
 * dataDir/destination.txt   this node's destination, for a built-in nodes list
 * dataDir/dht/              the DHT store ({@link FilePacketStore})
 * dataDir/peers.txt         peers seen, to rejoin after a restart
 * dataDir/relay.keys        the keys it relays with
 * dataDir/relays.dat        node records of other relays ({@link Relays})
 * dataDir/relay-pins.dat    the keys these are known by ({@link NodeKeyPins})
 * dataDir/builtin-line.txt  this node's line for a list of built-in nodes
 * </pre>
 *
 * On start the node joins through the built-in nodes and the peers it saved
 * last time; Bote kept such a peers file as well. The peer list is saved
 * every 10 minutes and on shutdown.
 */
public final class Node implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(Node.class.getName());
    public static final long SAVE_PEERS_MS = 10 * 60_000L;
    /** While the routing table is empty, the node tries to join again this often. */
    static final long REJOIN_MS = 2 * 60_000L;
    /** How often the node logs its routing table and request counts. */
    static final long STATS_MS = 5 * 60_000L;
    static final long RELAY_REFRESH_MS = Relays.ASK_AGAIN_MILLIS;

    private final Path dataDir;
    private final Path builtinNodes;
    private final Scheduler scheduler;
    private final Transport transport;
    private final Messenger messenger;
    private final DhtNode dht;
    private final Relays relays;
    private final String builtinLine;
    private final Scheduler.Cancellable[] saver = new Scheduler.Cancellable[1];
    private final Scheduler.Cancellable[] rejoiner = new Scheduler.Cancellable[1];
    private final Scheduler.Cancellable[] stats = new Scheduler.Cancellable[1];
    private final Scheduler.Cancellable[] relayRefresh = new Scheduler.Cancellable[1];
    private Messenger.Stats lastStats;
    private volatile boolean closed;

    /**
     * A node on an open transport; {@link #run} starts it. {@link #close}
     * closes the transport, and the scheduler if it is a {@link RealScheduler}.
     *
     * @param sendRate bytes a second of outgoing datagrams, 0 for no limit
     */
    public Node(Path dataDir, Path builtinNodes, long sendRate, Scheduler scheduler, Transport transport,
            ProtocolParams params) throws IOException {
        this(dataDir, builtinNodes, sendRate, scheduler, transport, params, true);
    }

    /** @param relaying whether it relays for others: one that is there for an hour only would take their packets with it */
    public Node(Path dataDir, Path builtinNodes, long sendRate, Scheduler scheduler, Transport transport,
            ProtocolParams params, boolean relaying) throws IOException {
        this.dataDir = dataDir;
        this.builtinNodes = builtinNodes;
        this.scheduler = scheduler;
        this.transport = transport;
        Files.createDirectories(dataDir);
        Files.write(dataDir.resolve("destination.txt"),
                (BuiltinNodes.encode(transport.localDestination()) + "\n").getBytes(StandardCharsets.US_ASCII));
        this.messenger = new Messenger(transport, scheduler, params, new SecureRandom(), RateLimits.DEFAULT,
                Messenger.DEFAULT_TIMEOUT, Messenger.DEFAULT_MAX_PENDING);
        messenger.setSendRate(sendRate);
        this.dht = new DhtNode(messenger, scheduler, FilePacketStore.open(dataDir.resolve("dht"), params),
                DhtConfig.DEFAULT, params, new Random(new SecureRandom().nextLong()), () -> null);
        // every node relays for others (M7): the more relays, the less any one of them sees
        byte[] seed = relaying ? transport.signingSeed() : null;
        if (seed != null) {
            RelayKeys keys = RelayKeys.load(dataDir.resolve("relay.keys"), transport.localDestination(),
                    seed, new SecureRandom());
            dht.enableRelaying(keys);
            this.builtinLine = new BuiltinNodes.Entry(transport.localDestination(), keys.signingKeyHash()).line();
        } else {
            this.builtinLine = new BuiltinNodes.Entry(transport.localDestination(), null).line();
        }
        this.relays = new Relays(dht, Relays.Settings.DEFAULT, new SecureRandom(),
                dataDir.resolve("relays.dat"), dataDir.resolve("relay-pins.dat"));
        Files.write(dataDir.resolve("builtin-line.txt"), (builtinLine + "\n").getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * Joins the network and starts maintenance. A join can fail (a router not
     * yet integrated, a lost first contact; m5.md): while the routing table
     * stays empty, the node tries again every two minutes.
     */
    public void run() throws IOException {
        // meanwhile others may have forgotten this node, and it them
        transport.onReconnect(() -> {
            try {
                if (!closed) {
                    join();
                }
            } catch (IOException e) {
                LOG.log(Level.WARNING, "cannot read the known nodes: " + e.getMessage());
            }
        });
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
            LOG.log(Level.INFO, "routing table " + dht.routingTable().size() + " peers; last "
                    + STATS_MS / 60_000 + " min: " + sent + " requests and answers sent, " + timeouts
                    + " timed out, " + limited + " refused by our rate limit");
            scheduleStats();
        });
    }

    private void scheduleRelayRefresh(long delay) {
        relayRefresh[0] = scheduler.schedule(delay, () -> {
            if (connected()) {
                relays.refresh();
            }
            scheduleRelayRefresh(RELAY_REFRESH_MS);
        });
    }

    private void join() throws IOException {
        List<BuiltinNodes.Entry> known = builtins();
        Map<Bytes32, Bytes32> keys = new HashMap<>();
        known.stream().filter(b -> b.key() != null).forEach(b -> keys.put(b.destination().nodeId(), b.key()));
        relays.setKnownKeys(keys);
        dht.setAnchors(destinations(known));
        List<I2PDestination> seeds = seeds();
        LOG.log(Level.INFO, "joining through " + seeds.size() + " known nodes");
        dht.bootstrap(seeds).whenComplete((n, e) -> {
            LOG.log(Level.INFO, e == null ? "joined; routing table has " + n + " peers" : "joining failed: " + e);
            if (e == null && !closed) {
                relays.refresh(); // mail waits for them
            }
        });
    }

    private void scheduleRejoin() {
        rejoiner[0] = scheduler.schedule(REJOIN_MS, () -> {
            if (closed) {
                return;
            }
            if (dht.routingTable().size() == 0 && connected()) {
                try {
                    join();
                } catch (IOException e) {
                    LOG.log(Level.WARNING, "cannot read the known nodes: " + e.getMessage());
                }
            }
            scheduleRejoin();
        });
    }

    private static List<I2PDestination> destinations(List<BuiltinNodes.Entry> known) {
        List<I2PDestination> out = new ArrayList<>();
        known.forEach(b -> out.add(b.destination()));
        return out;
    }

    private List<BuiltinNodes.Entry> builtins() throws IOException {
        if (!Files.exists(builtinNodes)) {
            LOG.log(Level.WARNING, "no built-in nodes file at " + builtinNodes);
            return List.of();
        }
        try (Reader r = Files.newBufferedReader(builtinNodes, StandardCharsets.US_ASCII)) {
            return BuiltinNodes.entries(r);
        }
    }

    /** The built-in nodes, the peers saved last time and the relays known then, without this node. */
    public List<I2PDestination> seeds() throws IOException {
        Set<I2PDestination> out = new LinkedHashSet<>(destinations(builtins()));
        Path peers = dataDir.resolve("peers.txt");
        if (Files.exists(peers)) {
            try {
                out.addAll(BuiltinNodes.read(new StringReader(
                        new String(Files.readAllBytes(peers), StandardCharsets.US_ASCII))));
            } catch (IOException e) {
                LOG.log(Level.WARNING, "ignoring unreadable " + peers + ": " + e.getMessage());
            }
        }
        out.addAll(relays.destinations());
        out.remove(transport.localDestination());
        return new ArrayList<>(out);
    }

    private void scheduleSave() {
        saver[0] = scheduler.schedule(SAVE_PEERS_MS, () -> {
            if (connected()) {
                savePeers(); // without a router nobody answers, and the list would lose them
            }
            if (!closed) {
                scheduleSave();
            }
        });
    }

    /**
     * Writes the peers of the routing table, most recently seen first. If none
     * of them answers, the list stays as it is: the router can be connected and
     * still have no way out, and then the old peers are better than none.
     */
    void savePeers() {
        List<I2PDestination> peers = dht.routingTable().reachable(Integer.MAX_VALUE, scheduler.now());
        if (peers.isEmpty()) {
            return;
        }
        StringBuilder b = new StringBuilder("# peers seen by this node; rewritten every 10 minutes\n");
        for (I2PDestination d : peers) {
            b.append(BuiltinNodes.encode(d)).append('\n');
        }
        Path f = dataDir.resolve("peers.txt");
        try {
            Path tmp = f.resolveSibling("peers.txt.tmp");
            Files.write(tmp, b.toString().getBytes(StandardCharsets.US_ASCII));
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOG.log(Level.WARNING, "cannot save peers: " + e.getMessage());
        }
    }

    public DhtNode dht() {
        return dht;
    }

    /** The relays this node knows, for its own mail (M7); peers without a known record are asked every two minutes. */
    public Relays relays() {
        return relays;
    }

    /** Whether there is a connection to the router; if it was lost, the transport makes it again by itself. */
    public boolean connected() {
        return transport.connection() == Transport.Connection.UP;
    }

    /** The connection to the network, for what a screen shows of it. */
    public Transport transport() {
        return transport;
    }

    public Messenger messenger() {
        return messenger;
    }

    /** This node's line for a list of built-in nodes: its destination, and what its ML-DSA key is known by. */
    public String builtinLine() {
        return builtinLine;
    }

    public I2PDestination destination() {
        return transport.localDestination();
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
        if (connected()) {
            quietly("saving the peers", this::savePeers);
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
            LOG.log(Level.WARNING, "error " + what, e);
        }
    }
}
