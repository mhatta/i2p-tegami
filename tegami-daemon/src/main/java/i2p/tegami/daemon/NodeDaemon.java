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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import i2p.tegami.crypto.DataLock;
import i2p.tegami.dht.BuiltinNodes;
import i2p.tegami.dht.DhtNode;
import i2p.tegami.dht.Node;
import i2p.tegami.dht.Peer;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.transport.Messenger;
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
 * </pre>
 *
 * and the files of {@link Node}, which does the work; this class adds the
 * configuration file and the admin interface.
 */
public final class NodeDaemon implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(NodeDaemon.class.getName());
    static final String VERSION = NodeDaemon.class.getPackage().getImplementationVersion() == null ? "dev"
            : NodeDaemon.class.getPackage().getImplementationVersion();

    private final Scheduler scheduler;
    private final Node node;
    private final AdminServer admin;
    private final long started;
    private DataLock lock;
    /** The list of built-in nodes, as it was at the start. */
    private final List<I2PDestination> builtin;

    /**
     * A node on an open transport; {@link #run} starts it. {@link #close}
     * closes the transport, and the scheduler if it is a {@link RealScheduler}.
     */
    public NodeDaemon(NodeConfig config, Scheduler scheduler, Transport transport, ProtocolParams params)
            throws IOException {
        this.scheduler = scheduler;
        this.started = scheduler.now();
        this.node = new Node(config.dataDir(), config.builtinNodes(), config.sendRateKiB() * 1024L, scheduler,
                transport, params);
        this.builtin = builtin(config.builtinNodes());
        this.admin = config.adminPort() == 0 ? null : new AdminServer(config.adminPort(), routes());
    }

    private static List<I2PDestination> builtin(Path list) throws IOException {
        if (!Files.exists(list)) {
            return List.of();
        }
        try (java.io.Reader r = Files.newBufferedReader(list, StandardCharsets.US_ASCII)) {
            return BuiltinNodes.read(r);
        }
    }

    /**
     * What to tell about a node that just made its keys: it is nobody's node
     * yet. A built-in node once went on as another one after an update, and
     * nobody noticed.
     */
    static String madeKeys(Path dataDir, I2PDestination made) {
        return "made new keys in " + dataDir.toAbsolutePath() + ": this is a new node, " + made.b32() + ". If it ran before, perhaps"
                + " from another directory, stop it and bring node.key and relay.keys from there, or others will not know it again";
    }

    /** Opens the I2CP session and starts the node. */
    public static NodeDaemon start(NodeConfig config) throws IOException, TransportException {
        DataLock lock = DataLock.take(config.dataDir());
        Transport t = null;
        NodeDaemon d;
        boolean known;
        try {
            if (config.adminPort() != 0) {
                AdminServer.checkFree(config.adminPort());
            }
            known = Files.exists(config.dataDir().resolve("node.key"));
            t = I2cpTransport.open(config.i2cp(), config.dataDir().resolve("node.key"));
            d = new NodeDaemon(config, new RealScheduler(4), t, ProtocolParams.DEFAULT);
        } catch (IOException | RuntimeException e) {
            if (t != null) {
                t.close();
            }
            lock.close();
            throw e;
        }
        d.lock = lock;
        if (!known) {
            LOG.log(Level.WARNING, madeKeys(config.dataDir(), d.destination()));
        }
        d.run();
        return d;
    }

    /** Joins the network and starts maintenance. */
    public void run() throws IOException {
        node.run();
    }

    public DhtNode dht() {
        return node.dht();
    }

    public I2PDestination destination() {
        return node.destination();
    }

    String builtinLine() {
        return node.builtinLine();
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
        s.put("destination", node.destination().b32());
        s.put("connected", node.connected());
        s.put("uptimeSeconds", (scheduler.now() - started) / 1000);
        s.put("routingTable", node.dht().routingTable().size());
        s.put("relaying", node.dht().relaying());
        s.put("relaysKnown", node.relays().known());
        int[] c = node.dht().storage().counts();
        Map<String, Object> st = new LinkedHashMap<>();
        st.put("emailPackets", c[0]);
        st.put("indexEntries", c[1]);
        st.put("keyBundles", c[2]);
        st.put("deletionRecords", c[3]);
        s.put("storage", st);
        Messenger.Stats m = node.messenger().stats();
        Map<String, Object> ms = new LinkedHashMap<>();
        ms.put("sent", m.sent());
        ms.put("received", m.received());
        ms.put("malformed", m.malformed());
        ms.put("unmatched", m.unmatched());
        ms.put("timeouts", m.timeouts());
        ms.put("rateLimited", m.rateLimited());
        ms.put("pending", m.pending());
        s.put("messages", ms);
        int self = builtin.indexOf(node.destination());
        s.put("builtinNumber", self < 0 ? null : self + 1);
        s.put("builtinNodes", builtinNodes());
        return s;
    }

    /** Each node of the list, and whether it answered when it was last asked; of this node itself it is {@code null}. */
    private List<Object> builtinNodes() {
        Map<I2PDestination, Peer> peers = new java.util.HashMap<>();
        node.dht().routingTable().peers().forEach(p -> peers.put(p.destination(), p));
        List<Object> out = new ArrayList<>();
        for (I2PDestination b : builtin) {
            Peer p = peers.get(b);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("number", out.size() + 1);
            m.put("destination", b.b32());
            m.put("answers", b.equals(node.destination()) ? null : p != null && p.failures() == 0);
            m.put("lastSeenSecondsAgo", p == null ? null : (scheduler.now() - p.lastSeen()) / 1000);
            out.add(m);
        }
        return out;
    }

    List<Object> peers() {
        List<Object> out = new ArrayList<>();
        long now = scheduler.now();
        for (Peer p : node.dht().routingTable().peers()) {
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
        if (admin != null) {
            try {
                admin.close();
            } catch (RuntimeException | LinkageError e) {
                LOG.log(Level.WARNING, "error closing the admin interface", e);
            }
        }
        node.close();
        if (lock != null) {
            try {
                lock.close();
            } catch (IOException e) {
                LOG.log(Level.FINE, "giving the data directory free", e);
            }
        }
    }
}
