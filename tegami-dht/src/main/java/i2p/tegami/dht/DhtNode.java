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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.InvalidPacketException;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.comm.CommPacket;
import i2p.tegami.protocol.comm.DeletionQuery;
import i2p.tegami.protocol.comm.EmailDeleteRequest;
import i2p.tegami.protocol.comm.FindCloseNodes;
import i2p.tegami.protocol.comm.IndexDeleteRequest;
import i2p.tegami.protocol.comm.NodeRecordRequest;
import i2p.tegami.protocol.comm.FetchRequest;
import i2p.tegami.protocol.comm.RelayReturn;
import i2p.tegami.protocol.comm.RelayRequest;
import i2p.tegami.protocol.comm.PeerListRequest;
import i2p.tegami.protocol.comm.Response;
import i2p.tegami.protocol.comm.RetrieveRequest;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.protocol.comm.StoreRequest;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.DeletionInfo;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.IndexCursor;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.NodeRecord;
import i2p.tegami.protocol.data.PeerList;
import i2p.tegami.protocol.data.Succession;
import i2p.tegami.protocol.data.SuccessionPart;
import i2p.tegami.transport.Messenger;
import i2p.tegami.transport.Reply;
import i2p.tegami.transport.RequestTimeoutException;
import i2p.tegami.transport.Scheduler;

/**
 * A DHT node (spec 6.3 to 6.5, 8.2, 9.5, 9.6): answers requests from other
 * nodes, and offers the mail layer (M4) store, retrieve and delete.
 *
 * <p>Requests handled: {@code S}, {@code Q}, {@code Y}, {@code D}, {@code X}
 * through {@link LocalStorage}; {@code F} and {@code A} from the routing
 * table; {@code O} with the node record given at construction. Relaying
 * ({@code R}, {@code K}, {@code G}) is M7 and is not answered.
 *
 * <p>Every node that sends a request is added to the routing table, as in
 * Bote; answers and timeouts of our own requests update it too.
 *
 * <p>Maintenance, after {@link #start()}: replication at start and every
 * hour (spec 9.6), bucket refresh (spec 6.3) and expiry (spec 7.7).
 *
 * <p>All results are futures completed on the scheduler's threads; none
 * completes exceptionally except where noted.
 */
public final class DhtNode implements AutoCloseable, MailNetwork {
    private static final Logger LOG = Logger.getLogger(DhtNode.class.getName());
    /** Parallel Q requests when one good answer is enough. */
    private static final int RETRIEVE_PARALLEL = 3;

    private final Messenger messenger;
    private final Scheduler scheduler;
    private final DhtConfig config;
    private final ProtocolParams params;
    private final Random random;
    private final Supplier<NodeRecord> nodeRecord;
    private final I2PDestination self;
    private final RoutingTable table;
    private final LocalStorage storage;
    private final Map<String, Scheduler.Cancellable> timers = new HashMap<>();
    private volatile boolean closed;
    private boolean replicating;
    private boolean refreshing;

    /** Outcome of a store: acknowledgements (status 0 or 7) against what is needed (spec 9.2). */
    public record StoreResult(Bytes32 key, int acks, int needed, int nodes, Map<String, Integer> answers) {
        public StoreResult(Bytes32 key, int acks, int needed, int nodes) {
            this(key, acks, needed, nodes, Map.of());
        }

        public boolean ok() {
            return acks >= needed;
        }

        /** For logs: "2 of 3 acks from 4 nodes (SUCCESS 2, STORAGE_FULL 1, no answer 1)". */
        @Override
        public String toString() {
            StringBuilder b = new StringBuilder();
            b.append(acks).append(" of ").append(needed).append(" acks from ").append(nodes).append(" nodes");
            if (!answers.isEmpty()) {
                b.append(" (");
                boolean first = true;
                for (Map.Entry<String, Integer> e : answers.entrySet()) {
                    b.append(first ? "" : ", ").append(e.getKey()).append(' ').append(e.getValue());
                    first = false;
                }
                b.append(')');
            }
            return b.toString();
        }
    }

    /**
     * A store in progress: {@code enough} completes as soon as the store has
     * succeeded or can no longer succeed, {@code all} once every node has
     * answered or timed out.
     */
    public record StoreProgress(CompletableFuture<StoreResult> enough, CompletableFuture<StoreResult> all) {
    }

    /**
     * @param nodeRecord this node's record for {@code O} requests; may return
     *        {@code null} until relaying exists (M7), which answers status 2
     */
    public DhtNode(Messenger messenger, Scheduler scheduler, PacketStore store, DhtConfig config,
            ProtocolParams params, Random random, Supplier<NodeRecord> nodeRecord) {
        this.messenger = messenger;
        this.scheduler = scheduler;
        this.config = config;
        this.params = params;
        this.random = random;
        this.nodeRecord = nodeRecord;
        this.self = messenger.localDestination();
        this.table = new RoutingTable(self, config, scheduler.now());
        this.storage = new LocalStorage(store, config);
        this.region = new Region(config.k());
        this.relay = new RelayService(this, params, new java.security.SecureRandom());
        messenger.setRequestHandler(this::handle);
    }

    public I2PDestination localDestination() {
        return self;
    }

    private final RelayService relay;

    /** Makes this node a relay with {@code keys} (spec 8.3); its {@code O} answers then carry their record. */
    public void enableRelaying(RelayKeys keys) {
        relay.setKeys(keys);
    }

    /** Whether this node relays for others. */
    public boolean relaying() {
        return relay.keys() != null;
    }

    RelayService relayService() {
        return relay;
    }

    Scheduler scheduler() {
        return scheduler;
    }

    ProtocolParams params() {
        return params;
    }

    /** The node record of {@code peer}, checked (spec 6.2), or empty. */
    CompletableFuture<Optional<NodeRecord>> nodeRecordOf(I2PDestination peer) {
        return askQuietly(peer, NodeRecordRequest::new).thenApply(r -> {
            NodeRecord n = r == null ? null : as(r, NodeRecord.class);
            if (n == null || !n.destination().equals(peer)) {
                return Optional.<NodeRecord>empty();
            }
            try {
                n.verify(scheduler.now());
                return Optional.of(n);
            } catch (i2p.tegami.protocol.InvalidPacketException e) {
                return Optional.<NodeRecord>empty();
            }
        });
    }

    /** Any deletion record of {@code key} from the closest nodes, for a fetch with DTYP T (spec 9.8). */
    public CompletableFuture<Optional<DeletionInfo>> retrieveDeletion(Bytes32 key) {
        return nodesFor(key).thenCompose(nodes -> askAll(nodes, cid -> new DeletionQuery(cid, key))
                .thenApply(rs -> {
                    for (Response r : rs) {
                        DeletionInfo t = r == null ? null : as(r, DeletionInfo.class);
                        if (t != null && t.entries().stream().anyMatch(e -> e.key().equals(key))) {
                            return Optional.of(t);
                        }
                    }
                    return Optional.empty();
                }));
    }

    public RoutingTable routingTable() {
        return table;
    }

    public LocalStorage storage() {
        return storage;
    }

    public DhtConfig config() {
        return config;
    }

    // ---- requests from other nodes

    Reply handle(I2PDestination from, CommPacket req) {
        long now = scheduler.now();
        table.seen(from, now);
        if (req instanceof StoreRequest s) {
            return Reply.of(storage.store(s.data(), now));
        }
        if (req instanceof RetrieveRequest q) {
            return storage.retrieve(q.dataType(), q.key(), q.minPow(), q.cursor());
        }
        if (req instanceof DeletionQuery y) {
            return storage.deletionQuery(y.key());
        }
        if (req instanceof EmailDeleteRequest d) {
            return Reply.of(storage.deleteEmail(d.key(), d.da(), now));
        }
        if (req instanceof IndexDeleteRequest x) {
            return Reply.of(storage.deleteIndexEntries(x.mailbox(), x.items(), now));
        }
        if (req instanceof FindCloseNodes f) {
            return Reply.of(peerList(table.closest(f.key(), config.k() + 1, now), from));
        }
        if (req instanceof PeerListRequest) {
            return Reply.of(peerList(table.reachable(config.k() + 1, now), from));
        }
        if (req instanceof NodeRecordRequest) {
            RelayKeys k = relay.keys();
            NodeRecord r = k != null ? k.record(now) : nodeRecord.get();
            return r == null ? Reply.of(Status.NO_DATA) : Reply.of(r);
        }
        if (req instanceof RelayRequest r) {
            return relay.onRelay(from, r, now);
        }
        if (req instanceof RelayReturn k) {
            return relay.onReturn(from, k, now);
        }
        if (req instanceof FetchRequest) {
            return Reply.of(Status.INVALID_PACKET); // a G comes only inside the last layer of an R (spec 8.3)
        }
        return null;
    }

    private PeerList peerList(List<I2PDestination> ds, I2PDestination exclude) {
        List<PeerList.Peer> out = new ArrayList<>();
        for (I2PDestination d : ds) {
            if (!d.equals(exclude) && out.size() < config.k()) {
                out.add(new PeerList.Peer(d, Protocol.VERSION));
            }
        }
        return new PeerList(out);
    }

    // ---- our own requests

    /**
     * Sends a request and records the outcome in the routing table: an answer
     * marks the peer alive (status 9 only as seen), a timeout counts as a
     * failure. Completes exceptionally if no answer comes.
     */
    CompletableFuture<Response> ask(I2PDestination to, Function<Bytes32, ? extends CommPacket> build) {
        return ask(to, build, 0);
    }

    /** Is told of each request whether it was answered, and after how long. */
    interface Answers {
        void asked(I2PDestination to, boolean answered, long millis);
    }

    private volatile Answers answers;

    /** For measurements only ({@link Probe}). */
    void setAnswers(Answers a) {
        answers = a;
    }

    private CompletableFuture<Response> ask(I2PDestination to, Function<Bytes32, ? extends CommPacket> build,
            long resendMillis) {
        long asked = scheduler.now();
        return messenger.request(to, build, resendMillis).whenComplete((r, e) -> {
            long now = scheduler.now();
            Answers a = answers;
            if (a != null && (e == null || unwrap(e) instanceof RequestTimeoutException)) {
                a.asked(to, e == null, now - asked);
            }
            if (e == null) {
                if (r.status() == Status.RATE_LIMITED) {
                    table.seen(to, now);
                } else {
                    table.responded(to, now);
                }
            } else if (unwrap(e) instanceof RequestTimeoutException) {
                table.noResponse(to, now);
            }
        });
    }

    /** As {@link #ask}, but completes with {@code null} instead of an exception. */
    CompletableFuture<Response> askQuietly(I2PDestination to, Function<Bytes32, ? extends CommPacket> build) {
        return ask(to, build).handle((r, e) -> e == null ? r : null);
    }

    /** When a packet for a relay is sent again: longer than nearly every answer takes. */
    static final long RELAY_RESEND_MILLIS = 8_000;

    /**
     * Hands a relay packet ({@code R} or {@code K}) to the next node, and once
     * more if no answer comes: with a dozen datagrams on a relayed path and
     * back, each lost one would cost the whole path. A relay that got both
     * carries one and answers status 7 to the other (spec 7.1).
     */
    CompletableFuture<Response> handOn(I2PDestination to, Function<Bytes32, ? extends CommPacket> build) {
        return ask(to, build, RELAY_RESEND_MILLIS).handle((r, e) -> e == null ? r : null);
    }

    private static Throwable unwrap(Throwable e) {
        return e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
    }

    /**
     * The {@code k} nodes closest to {@code key}, possibly including this one
     * (spec 6.1); more if the ways there do not agree ({@link NodeLookup}).
     */
    public CompletableFuture<List<I2PDestination>> findClosest(Bytes32 key) {
        return new NodeLookup(key, self, table, this::ask, scheduler, config, params).run(List.of());
    }

    private final Region region;

    /** About how many nodes the network has, or 0 as long as too little is known (spec 6.8). */
    public double networkSize() {
        return region.networkSize();
    }

    /** Looks up a random key, to see how far its closest nodes are. */
    CompletableFuture<Void> sampleNetwork() {
        byte[] b = new byte[Bytes32.SIZE];
        random.nextBytes(b);
        Bytes32 key = Bytes32.of(b);
        return findClosest(key).thenAccept(l -> region.sample(key, l));
    }

    /**
     * The closest nodes to {@code key} and, if somebody has crowded round it,
     * others from the region that would hold {@code k} nodes without them
     * (spec 6.8). They are found with lookups of other keys there: all
     * that is known near the key itself may belong to whoever crowds it.
     */
    private CompletableFuture<Near> findNear(Bytes32 key) {
        return findClosest(key).thenCompose(closest -> {
            java.math.BigInteger r = region.crowded(key, closest);
            if (r == null) {
                return CompletableFuture.completedFuture(new Near(closest, List.of()));
            }
            Set<I2PDestination> found = java.util.Collections.synchronizedSet(new LinkedHashSet<>());
            List<CompletableFuture<Void>> fs = new ArrayList<>();
            for (Bytes32 t : Region.targets(key, r, random)) {
                fs.add(findClosest(t).thenAccept(found::addAll));
            }
            return CompletableFuture.allOf(fs.toArray(new CompletableFuture<?>[0])).thenApply(v -> new Near(closest,
                    Region.others(key, r, List.copyOf(found), closest, Region.MOST * config.k(), random)));
        });
    }

    /** The {@code closest} nodes to a key, and {@code others} in its region if it is crowded. */
    private record Near(List<I2PDestination> closest, List<I2PDestination> others) {
        /** One of each in turn, so that a retrieval that asks a few at a time has both. */
        List<I2PDestination> all() {
            List<I2PDestination> out = new ArrayList<>();
            for (int i = 0; i < Math.max(closest.size(), others.size()); i++) {
                if (i < closest.size()) {
                    out.add(closest.get(i));
                }
                if (i < others.size()) {
                    out.add(others.get(i));
                }
            }
            return out;
        }
    }

    /** The peers to give a copy of what is stored at {@code key}, from the routing table alone. */
    List<I2PDestination> peersFor(Bytes32 key) {
        List<I2PDestination> all = table.closest(key, Integer.MAX_VALUE, scheduler.now());
        List<I2PDestination> closest = all.subList(0, Math.min(config.k(), all.size()));
        java.math.BigInteger r = region.crowded(key, closest);
        if (r == null) {
            return List.copyOf(closest);
        }
        return new Near(closest, Region.others(key, r, all, closest, config.k(), random)).all();
    }

    private volatile List<I2PDestination> anchors = List.of();

    /**
     * Sets the anchors: nodes at which everything is stored, and which are
     * asked for everything, besides the {@code k} closest (spec 6.8). They
     * must be the same for everybody, so they are the built-in nodes. While
     * the network is small, anyone can place enough nodes around a key to be
     * all of the closest, and could make what is stored there disappear.
     */
    public void setAnchors(Collection<I2PDestination> nodes) {
        Set<I2PDestination> out = new LinkedHashSet<>(nodes);
        out.removeIf(table::isLeftOut);
        anchors = List.copyOf(out);
    }

    /** The nodes for an item: the {@code k} closest, those of a crowded region, and the anchors. */
    private CompletableFuture<List<I2PDestination>> nodesFor(Bytes32 key) {
        return findNear(key).thenApply(n -> withAnchors(n.all()));
    }

    /** Every third is an anchor, so that a retrieval, which asks three at a time, soon comes to one. */
    private List<I2PDestination> withAnchors(List<I2PDestination> closest) {
        List<I2PDestination> extra = new ArrayList<>(anchors);
        extra.removeAll(closest);
        List<I2PDestination> out = new ArrayList<>();
        for (I2PDestination n : closest) {
            out.add(n);
            if (out.size() % 3 == 2 && !extra.isEmpty()) {
                out.add(extra.remove(0));
            }
        }
        out.addAll(extra);
        return out;
    }

    /**
     * Joins the network (spec 6.4): asks each built-in node for peers with
     * {@code A}, then looks up this node's own ID starting from them. The
     * lookup starts when every built-in node has answered, or after
     * {@code findTimeout}; the built-in nodes are seeds either way.
     *
     * @return the size of the routing table afterwards
     */
    public CompletableFuture<Integer> bootstrap(Collection<I2PDestination> builtins) {
        Set<I2PDestination> seeds = new LinkedHashSet<>();
        List<CompletableFuture<Void>> fs = new ArrayList<>();
        for (I2PDestination b : builtins) {
            if (b.equals(self) || table.isLeftOut(b)) {
                continue;
            }
            seeds.add(b);
            fs.add(askQuietly(b, PeerListRequest::new).thenAccept(r -> {
                PeerList l = r == null ? null : as(r, PeerList.class);
                if (l != null) {
                    synchronized (seeds) {
                        for (PeerList.Peer p : l.peers()) {
                            seeds.add(p.destination());
                        }
                    }
                }
            }));
        }
        CompletableFuture<Void> wait = new CompletableFuture<>();
        Scheduler.Cancellable t = scheduler.schedule(config.findTimeout().toMillis(), () -> wait.complete(null));
        CompletableFuture.allOf(fs.toArray(new CompletableFuture<?>[0])).thenRun(() -> {
            t.cancel();
            wait.complete(null);
        });
        return wait.thenCompose(v -> {
            List<I2PDestination> s;
            synchronized (seeds) {
                s = new ArrayList<>(seeds);
            }
            return new NodeLookup(self.nodeId(), self, table, this::ask, scheduler, config, params).run(s);
        }).thenApply(l -> table.size());
    }

    private <T extends DataPacket> T as(Response r, Class<T> type) {
        if (r.status() != Status.SUCCESS) {
            return null;
        }
        try {
            DataPacket p = r.dataPacket(params);
            return type.isInstance(p) ? type.cast(p) : null;
        } catch (MalformedPacketException e) {
            return null;
        }
    }

    // ---- store, retrieve, delete for the mail layer

    /** The DHT key a packet is stored under (spec 7). */
    public static Bytes32 keyOf(DataPacket p) {
        if (p instanceof EmailPacket e) {
            return e.key();
        }
        if (p instanceof IndexPacket i) {
            return i.mailbox();
        }
        if (p instanceof KeyBundle b) {
            return b.bkey();
        }
        if (p instanceof SuccessionPart c) {
            return c.bkey();
        }
        throw new IllegalArgumentException("not a storable packet");
    }

    /**
     * Stores an E, an I with one entry, or a B on the {@code k} closest nodes,
     * others in their region if it is crowded, and the anchors (spec 6.2). Succeeds when {@code min(storeMinAck, nodes found)} nodes
     * answered 0 or 7; the result comes as soon as that is reached, and the
     * requests to the other nodes go on (see {@link #storeTracked}). Retrying
     * a failed store is left to the caller.
     */
    public CompletableFuture<StoreResult> store(DataPacket packet) {
        return storeTracked(packet).enough();
    }

    /** How long a store reuses the nodes found for the same key. */
    static final long STORE_LOOKUP_REUSE_MS = 60_000;
    private static final int STORE_LOOKUP_REUSE_KEYS = 64;
    /** The {@code closest} nodes, {@code nodes} with the anchors, and when they were looked up. */
    private record Found(List<I2PDestination> closest, List<I2PDestination> nodes, long time) {
    }
    private final Map<Bytes32, Found> storeLookups = new java.util.LinkedHashMap<>(16, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<Bytes32, Found> eldest) {
            return size() > STORE_LOOKUP_REUSE_KEYS;
        }
    };

    /**
     * The nodes to store at, reused for {@link #STORE_LOOKUP_REUSE_MS}: every
     * fragment of a mail stores an Index entry under the same mailbox key, and
     * looking it up again for each one cost a request per fragment. A store
     * that fails forgets them.
     */
    private CompletableFuture<Found> nodesForStore(Bytes32 key) {
        long now = scheduler.now();
        synchronized (storeLookups) {
            Found f = storeLookups.get(key);
            if (f != null && now - f.time() < STORE_LOOKUP_REUSE_MS) {
                return CompletableFuture.completedFuture(f);
            }
        }
        return findNear(key).thenApply(near -> {
            Found f = new Found(near.closest(), withAnchors(near.all()), now);
            synchronized (storeLookups) {
                storeLookups.put(key, f);
            }
            return f;
        });
    }

    private void forgetLookup(Bytes32 key) {
        synchronized (storeLookups) {
            storeLookups.remove(key);
        }
    }

    /** As {@link #store}, and also tells when every one of the {@code k} nodes has answered. */
    public StoreProgress storeTracked(DataPacket packet) {
        Bytes32 key = keyOf(packet);
        StoreRequest check = new StoreRequest(Bytes32.ZERO, packet); // validates the packet type
        CompletableFuture<StoreResult> enough = new CompletableFuture<>();
        CompletableFuture<StoreResult> all = new CompletableFuture<>();
        nodesForStore(key).whenComplete((found, e) -> {
            if (e != null) {
                enough.completeExceptionally(e);
                all.completeExceptionally(e);
                return;
            }
            List<I2PDestination> nodes = found.nodes();
            // an anchor that is away does not raise the bar
            int needed = Math.min(config.storeMinAck(), Math.max(1, found.closest().size()));
            int[] counts = new int[2]; // acks, answers (including timeouts)
            Map<String, Integer> answers = new java.util.TreeMap<>();
            Function<Status, Void> tally = st -> {
                StoreResult snapshot = null;
                boolean last;
                synchronized (counts) {
                    if (st == Status.SUCCESS || st == Status.DUPLICATE) {
                        counts[0]++;
                    }
                    counts[1]++;
                    answers.merge(st == null ? "no answer" : st.name(), 1, Integer::sum);
                    last = counts[1] == nodes.size();
                    if (counts[0] >= needed || nodes.size() - counts[1] < needed - counts[0] || last) {
                        snapshot = new StoreResult(key, counts[0], needed, nodes.size(), Map.copyOf(answers));
                    }
                }
                if (snapshot != null) {
                    if (!snapshot.ok()) {
                        forgetLookup(key); // the next try looks again
                    }
                    enough.complete(snapshot);
                    if (last) {
                        all.complete(snapshot);
                    }
                }
                return null;
            };
            for (I2PDestination n : nodes) {
                if (n.equals(self)) {
                    tally.apply(storage.store(check.data(), scheduler.now()));
                } else {
                    CompletableFuture<Response> f = askQuietly(n, cid -> new StoreRequest(cid, packet));
                    if (!found.closest().contains(n)) {
                        // answers of the closest can be enough, but they may lie: try an anchor twice
                        f = f.thenCompose(r -> r != null ? CompletableFuture.completedFuture(r)
                                : askQuietly(n, cid -> new StoreRequest(cid, packet)));
                    }
                    f.thenAccept(r -> tally.apply(r == null ? null : r.status()));
                }
            }
        });
        return new StoreProgress(enough, all);
    }

    /** Fetches an Email packet whose {@code KEY} checks out (spec 9.4). */
    public CompletableFuture<Optional<EmailPacket>> retrieveEmail(Bytes32 key) {
        return retrieveEmailAt(key).thenApply(Located::value);
    }

    /** A retrieval's result and the nodes it found, for a deletion that follows. */
    public record Located<T>(Optional<T> value, List<I2PDestination> nodes) {
    }

    /**
     * As {@link #retrieveEmail}, and also returns the {@code k} closest nodes,
     * so that {@link #deleteEmail(Bytes32, Bytes32, List)} needs no second
     * lookup.
     */
    public CompletableFuture<Located<EmailPacket>> retrieveEmailAt(Bytes32 key) {
        return nodesFor(key).thenCompose(nodes -> firstValid(nodes, cid -> new RetrieveRequest(cid, DataPacket.TYPE_EMAIL, key), r -> {
            EmailPacket e = as(r, EmailPacket.class);
            if (e == null || !e.key().equals(key)) {
                return null;
            }
            try {
                e.verifyKey();
                return e;
            } catch (InvalidPacketException ex) {
                return null;
            }
        }, () -> storage.email(key)).thenApply(v -> new Located<>(v, nodes)));
    }

    /** Whether another node has the Email packet {@code key}; for measurements, which must not count the copy here. */
    CompletableFuture<Boolean> isElsewhere(Bytes32 key) {
        return nodesFor(key).thenCompose(nodes -> firstValid(nodes.stream().filter(n -> !n.equals(self)).collect(Collectors.toList()),
                cid -> new RetrieveRequest(cid, DataPacket.TYPE_EMAIL, key), r -> {
                    EmailPacket e = as(r, EmailPacket.class);
                    return e != null && e.key().equals(key) ? e : null;
                }, () -> null)).thenApply(Optional::isPresent);
    }

    /** Certificates that were checked, by {@code HC}. */
    private final Map<Bytes32, Succession> successions = new java.util.LinkedHashMap<>(16, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<Bytes32, Succession> eldest) {
            return size() > 32;
        }
    };
    /** For so many different certificates it is looked whether they are right, when nodes answer with different ones. */
    private static final int MAX_CERTIFICATES_TRIED = 4;

    /**
     * Fetches the newest valid key bundle at {@code bkey} from all {@code k}
     * closest nodes (spec 6.5). One of a replaced signing key counts only with
     * its certificate, which is fetched as well; then it is preferred to any
     * without one, and that of the latest certificate to the others.
     */
    public CompletableFuture<Optional<KeyBundle>> retrieveBundle(Bytes32 bkey) {
        return nodesFor(bkey).thenCompose(nodes -> askAll(nodes, cid -> new RetrieveRequest(cid,
                DataPacket.TYPE_BUNDLE, bkey)).thenCompose(rs -> {
                    List<KeyBundle> found = new ArrayList<>();
                    for (Response r : rs) {
                        KeyBundle b = r == null ? null : as(r, KeyBundle.class);
                        if (b != null) {
                            found.add(b);
                        }
                    }
                    if (nodes.contains(self) && storage.bundle(bkey) != null) {
                        found.add(storage.bundle(bkey));
                    }
                    KeyBundle first = null;
                    Map<Bytes32, KeyBundle> replaced = new HashMap<>();
                    Map<Bytes32, Integer> votes = new HashMap<>();
                    for (KeyBundle b : found) {
                        try {
                            b.verifyForStorage(bkey, scheduler.now());
                        } catch (InvalidPacketException e) {
                            continue;
                        }
                        if (b.isReplaced()) {
                            replaced.merge(b.succession(), b, (x, y) -> y.supersedes(x) ? y : x);
                            votes.merge(b.succession(), 1, Integer::sum);
                        } else if (first == null || b.supersedes(first)) {
                            first = b;
                        }
                    }
                    if (replaced.isEmpty()) {
                        return CompletableFuture.completedFuture(Optional.ofNullable(first));
                    }
                    return withCertificate(nodes, bkey, first, replaced, votes);
                }));
    }

    private CompletableFuture<Optional<KeyBundle>> withCertificate(List<I2PDestination> nodes, Bytes32 bkey,
            KeyBundle without, Map<Bytes32, KeyBundle> replaced, Map<Bytes32, Integer> votes) {
        List<Bytes32> hcs = new ArrayList<>(replaced.keySet());
        hcs.sort(java.util.Comparator.comparing((Bytes32 h) -> -votes.get(h)));
        List<CompletableFuture<Optional<Succession>>> fs = new ArrayList<>();
        for (Bytes32 hc : hcs.subList(0, Math.min(MAX_CERTIFICATES_TRIED, hcs.size()))) {
            fs.add(retrieveSuccession(nodes, bkey, hc));
        }
        return CompletableFuture.allOf(fs.toArray(new CompletableFuture<?>[0])).thenApply(v -> {
            Succession latest = null;
            KeyBundle best = without;
            for (CompletableFuture<Optional<Succession>> f : fs) {
                Succession s = f.join().orElse(null);
                if (s == null || latest != null && s.since() <= latest.since()
                        || s.since() > scheduler.now() + Protocol.BUNDLE_MAX_FUTURE.toMillis()) {
                    continue;
                }
                KeyBundle b = replaced.get(s.hash());
                try {
                    b.verifyWith(s);
                } catch (InvalidPacketException e) {
                    continue;
                }
                latest = s;
                best = b;
            }
            return Optional.ofNullable(best);
        });
    }

    @Override
    public CompletableFuture<Optional<Succession>> retrieveSuccession(Bytes32 bkey, Bytes32 hc) {
        return nodesFor(bkey).thenCompose(nodes -> retrieveSuccession(nodes, bkey, hc));
    }

    private CompletableFuture<Optional<Succession>> retrieveSuccession(List<I2PDestination> nodes, Bytes32 bkey,
            Bytes32 hc) {
        synchronized (successions) {
            Succession s = successions.get(hc);
            if (s != null && KeyBundle.bkey(s.address().hash()).equals(bkey)) {
                return CompletableFuture.completedFuture(Optional.of(s));
            }
        }
        return joined(bkey, hc, part -> retrieveSuccessionPart(nodes, bkey, hc, part)).thenApply(o -> {
            o.ifPresent(s -> {
                synchronized (successions) {
                    successions.put(hc, s);
                }
            });
            return o;
        });
    }

    /** One part of the certificate {@code hc}, which it fits; whether the certificate is right is not known by it. */
    CompletableFuture<Optional<SuccessionPart>> retrieveSuccessionPart(Bytes32 bkey, Bytes32 hc, int part) {
        return nodesFor(bkey).thenCompose(nodes -> retrieveSuccessionPart(nodes, bkey, hc, part));
    }

    private CompletableFuture<Optional<SuccessionPart>> retrieveSuccessionPart(List<I2PDestination> nodes,
            Bytes32 bkey, Bytes32 hc, int part) {
        return firstValid(nodes, cid -> RetrieveRequest.succession(cid, bkey, hc, part),
                r -> fits(as(r, SuccessionPart.class), bkey, hc, part), () -> storage.successionPart(bkey, hc, part));
    }

    /** {@code p} if it is that part of that certificate, else {@code null}. */
    static SuccessionPart fits(DataPacket p, Bytes32 bkey, Bytes32 hc, int part) {
        return p instanceof SuccessionPart c && c.part() == part && c.hash().equals(hc) && c.bkey().equals(bkey)
                ? c : null;
    }

    /** Fetches all parts of a certificate, puts them together and checks it; empty if that fails. */
    static CompletableFuture<Optional<Succession>> joined(Bytes32 bkey, Bytes32 hc,
            java.util.function.IntFunction<CompletableFuture<Optional<SuccessionPart>>> fetch) {
        List<CompletableFuture<Optional<SuccessionPart>>> fs = new ArrayList<>();
        for (int i = 0; i < Succession.PARTS; i++) {
            fs.add(fetch.apply(i));
        }
        return CompletableFuture.allOf(fs.toArray(new CompletableFuture<?>[0])).thenApply(v -> {
            List<SuccessionPart> parts = new ArrayList<>();
            for (CompletableFuture<Optional<SuccessionPart>> f : fs) {
                f.join().ifPresent(parts::add);
            }
            try {
                Succession s = Succession.join(parts);
                Bytes32 ah = Bytes32.of(s.address().hash());
                if (!KeyBundle.bkey(ah.bytes()).equals(bkey) || !s.hash().equals(hc)) {
                    return Optional.<Succession>empty();
                }
                s.verifyFor(ah);
                return Optional.of(s);
            } catch (MalformedPacketException | InvalidPacketException e) {
                return Optional.<Succession>empty();
            }
        });
    }

    /** The first page of a mailbox's Index, with no minimum proof of work. */
    public CompletableFuture<List<IndexPacket.Entry>> retrieveIndex(Bytes32 mbx) {
        return retrieveIndex(mbx, 0, IndexCursor.START).thenApply(IndexPage::entries);
    }

    /**
     * One page of a mailbox's Index: from all {@code k} closest nodes, the
     * entries with at least {@code minPow} that come after {@code after},
     * newest first (spec 7.3), merged. Entries whose proof of work is invalid
     * are dropped; whether it is enough is the caller's decision (spec 9.4).
     * The page's {@code next} is where to go on from, or empty when no node
     * had more: a node that filled its answer may hold older entries, so the
     * next page starts after the newest of the last entries of those answers,
     * and no entry is skipped. It fails if peers are known and none answered.
     */
    public CompletableFuture<IndexPage> retrieveIndex(Bytes32 mbx, int minPow, IndexCursor after) {
        return nodesFor(mbx).thenCompose(nodes -> askAll(nodes, cid -> RetrieveRequest.index(cid, mbx, minPow,
                after)).thenApply(rs -> {
                    if (rs.stream().allMatch(java.util.Objects::isNull) && table.size() > 0) {
                        // an empty page would say that there is no mail
                        throw new CompletionException(new java.io.IOException("no storage node answered"));
                    }
                    List<List<IndexPacket.Entry>> answers = new ArrayList<>();
                    for (Response r : rs) {
                        IndexPacket p = r == null ? null : as(r, IndexPacket.class);
                        if (p != null && p.mailbox().equals(mbx)) {
                            answers.add(p.entries());
                        }
                    }
                    if (nodes.contains(self)) {
                        answers.add(storage.indexPage(mbx, minPow, after));
                    }
                    Map<Bytes32, IndexPacket.Entry> merged = new HashMap<>();
                    IndexPacket.Entry resume = null;
                    for (List<IndexPacket.Entry> a : answers) {
                        IndexPacket.Entry last = null;
                        for (IndexPacket.Entry e : a) {
                            if (!after.admits(e) || e.pow().difficulty() < minPow) {
                                continue; // not what was asked for
                            }
                            last = last == null || IndexCursor.newestFirst(e, last) > 0 ? e : last;
                            if (e.pow().verify(mbx, e.key())) {
                                merged.merge(e.key(), e, DhtNode::better);
                            }
                        }
                        if (a.size() >= Protocol.INDEX_RESPONSE_MAX && last != null
                                && (resume == null || IndexCursor.newestFirst(last, resume) < 0)) {
                            resume = last;
                        }
                    }
                    List<IndexPacket.Entry> out = new ArrayList<>(merged.values());
                    out.sort(IndexCursor::newestFirst);
                    return new IndexPage(out, resume == null ? Optional.empty()
                            : Optional.of(IndexCursor.after(resume)));
                }));
    }

    /** Of two entries for a {@code KEY}, the one a hostile node is less likely to have made up: more work, then later. */
    static IndexPacket.Entry better(IndexPacket.Entry a, IndexPacket.Entry b) {
        int d = Integer.compare(a.pow().difficulty(), b.pow().difficulty());
        return d > 0 || d == 0 && a.time() >= b.time() ? a : b;
    }

    /** One page of an Index: its entries, newest first, and where the next page starts. */
    public record IndexPage(List<IndexPacket.Entry> entries, Optional<IndexCursor> next) {
    }

    /**
     * Asks the closest nodes with {@code Y} whether {@code key} was deleted,
     * and returns the record if its {@code DA} matches {@code dv} (spec 9.8).
     */
    public CompletableFuture<Optional<DeletionInfo.Entry>> queryDeletion(Bytes32 key, Bytes32 dv) {
        Predicate<DeletionInfo.Entry> valid = e -> e.key().equals(key)
                && EmailPacket.dvOf(e.da()).constantTimeEquals(dv);
        return nodesFor(key).thenCompose(nodes -> askAll(nodes, cid -> new DeletionQuery(cid, key))
                .thenApply(rs -> {
                    for (Response r : rs) {
                        DeletionInfo t = r == null ? null : as(r, DeletionInfo.class);
                        if (t != null) {
                            for (DeletionInfo.Entry e : t.entries()) {
                                if (valid.test(e)) {
                                    return Optional.of(e);
                                }
                            }
                        }
                    }
                    return Optional.empty();
                }));
    }

    /**
     * Sends {@code D} to the {@code k} nodes closest to {@code key} (spec 9.5).
     *
     * @return how many other nodes no longer hold it (status 0 or 2) within {@code findTimeout}; the
     *         other requests go on
     */
    public CompletableFuture<Integer> deleteEmail(Bytes32 key, Bytes32 da) {
        return nodesFor(key).thenCompose(nodes -> deleteEmail(key, da, nodes));
    }

    /** As {@link #deleteEmail(Bytes32, Bytes32)}, on nodes a retrieval has just found; looks them up if empty. */
    public CompletableFuture<Integer> deleteEmail(Bytes32 key, Bytes32 da, List<I2PDestination> nodes) {
        if (nodes.isEmpty()) {
            return nodesFor(key).thenCompose(ns -> ns.isEmpty() ? CompletableFuture.completedFuture(0)
                    : deleteEmail(key, da, ns));
        }
        List<CompletableFuture<Status>> fs = new ArrayList<>();
        for (I2PDestination n : nodes) {
            if (n.equals(self)) {
                storage.deleteEmail(key, da, scheduler.now());
            } else {
                fs.add(askQuietly(n, cid -> new EmailDeleteRequest(cid, key, da))
                        .thenApply(r -> r == null ? null : r.status()));
            }
        }
        return within(fs).thenApply(DhtNode::gone);
    }

    /**
     * Sends {@code X} to the {@code k} nodes closest to {@code mbx} (spec 9.5).
     *
     * @return how many other nodes no longer hold it (status 0 or 2) within {@code findTimeout}; the
     *         other requests go on
     */
    public CompletableFuture<Integer> deleteIndexEntries(Bytes32 mbx, List<IndexDeleteRequest.Item> items) {
        return nodesFor(mbx).thenCompose(nodes -> {
            List<CompletableFuture<Status>> fs = new ArrayList<>();
            for (I2PDestination n : nodes) {
                if (n.equals(self)) {
                    storage.deleteIndexEntries(mbx, items, scheduler.now());
                } else {
                    fs.add(askQuietly(n, cid -> new IndexDeleteRequest(cid, mbx, items))
                            .thenApply(r -> r == null ? null : r.status()));
                }
            }
            return within(fs).thenApply(DhtNode::gone);
        });
    }

    /** How many of the nodes asked no longer hold what was to be deleted: deleted now, or not there. */
    private static int gone(List<Status> statuses) {
        int n = 0;
        for (Status s : statuses) {
            if (s == Status.SUCCESS || s == Status.NO_DATA) {
                n++;
            }
        }
        return n;
    }

    /** The least time given to the last few nodes once most have answered. */
    static final long STRAGGLER_MIN_MS = 2_000;

    /**
     * Asks every node and collects the answers that arrive within
     * {@code findTimeout}, or all of them if they come sooner; a node that has
     * not answered by then counts as {@code null}. Once three quarters have
     * answered, an anchor among them if there are any, the others get as long
     * again: one lost datagram would otherwise cost the whole
     * {@code findTimeout}, and I2P loses some all the time. If nobody has answered by
     * then, it waits for the first answer (or for every request to end):
     * right after start every round trip can be slow, and giving up would
     * report a key bundle or Index entries as missing. The requests keep the
     * full request timeout, so the routing table judges the peers as usual.
     */
    private CompletableFuture<List<Response>> askAll(List<I2PDestination> nodes,
            Function<Bytes32, ? extends CommPacket> build) {
        List<CompletableFuture<Response>> fs = new ArrayList<>();
        List<CompletableFuture<Response>> trusted = new ArrayList<>();
        for (I2PDestination n : nodes) {
            if (!n.equals(self)) {
                CompletableFuture<Response> f = askQuietly(n, build);
                fs.add(f);
                if (anchors.contains(n)) {
                    trusted.add(f);
                }
            }
        }
        CompletableFuture<Void> most = most(fs, trusted, (fs.size() * 3 + 3) / 4);
        return CompletableFuture.anyOf(untilAnswered(fs), most).thenApply(v -> {
            List<Response> out = new ArrayList<>();
            for (CompletableFuture<Response> f : fs) {
                out.add(f.getNow(null));
            }
            return out;
        });
    }

    /**
     * Completes some time after {@code enough} of {@code fs} have a non-null
     * result, one of {@code trusted} among them unless that is empty: as long
     * after as they took, and at least {@value #STRAGGLER_MIN_MS} ms.
     */
    private <T> CompletableFuture<Void> most(List<CompletableFuture<T>> fs, List<CompletableFuture<T>> trusted,
            int enough) {
        CompletableFuture<Void> due = new CompletableFuture<>();
        long start = scheduler.now();
        boolean[] started = {false};
        for (CompletableFuture<T> f : fs) {
            f.thenRun(() -> {
                synchronized (started) {
                    if (started[0] || fs.stream().filter(x -> x.getNow(null) != null).count() < enough
                            || !trusted.isEmpty() && trusted.stream().allMatch(x -> x.getNow(null) == null)) {
                        return;
                    }
                    started[0] = true;
                }
                scheduler.schedule(Math.max(STRAGGLER_MIN_MS, scheduler.now() - start), () -> due.complete(null));
            });
        }
        return due;
    }

    /**
     * Completes when all of {@code fs} are done; or after {@code findTimeout}
     * if one of them has a non-null result by then; or else
     * {@code findTimeout} after the first one has.
     */
    private <T> CompletableFuture<Void> untilAnswered(List<CompletableFuture<T>> fs) {
        CompletableFuture<Void> due = new CompletableFuture<>();
        boolean[] late = {false};
        Scheduler.Cancellable t = scheduler.schedule(config.findTimeout().toMillis(), () -> {
            synchronized (late) {
                late[0] = true;
            }
            for (CompletableFuture<T> f : fs) {
                if (f.getNow(null) != null) {
                    due.complete(null);
                    return;
                }
            }
        });
        boolean[] grace = {false};
        for (CompletableFuture<T> f : fs) {
            f.thenAccept(v -> {
                boolean start;
                synchronized (late) {
                    start = v != null && late[0] && !grace[0];
                    if (start) {
                        grace[0] = true;
                    }
                }
                if (start) {
                    // the first answer came late: give the others as long again
                    scheduler.schedule(config.findTimeout().toMillis(), () -> due.complete(null));
                }
            });
        }
        CompletableFuture.allOf(fs.toArray(new CompletableFuture<?>[0])).whenComplete((v, e) -> {
            t.cancel();
            due.complete(null);
        });
        return due;
    }

    /**
     * Asks the nodes in order of distance, {@value #RETRIEVE_PARALLEL} at a
     * time, and returns the first answer that {@code check} accepts as soon as
     * it arrives. The next batch is asked when the current one has answered,
     * when all but one have and that one takes twice as long, or when
     * {@code findTimeout} has passed. The local store is consulted first if
     * this node is among them.
     */
    private <T> CompletableFuture<Optional<T>> firstValid(List<I2PDestination> nodes,
            Function<Bytes32, RetrieveRequest> build, Function<Response, T> check, Supplier<T> local) {
        if (nodes.contains(self)) {
            T t = local.get();
            if (t != null) {
                return CompletableFuture.completedFuture(Optional.of(t));
            }
        }
        List<I2PDestination> others = new ArrayList<>(nodes);
        others.remove(self);
        return firstValid(others, 0, build, check);
    }

    private <T> CompletableFuture<Optional<T>> firstValid(List<I2PDestination> nodes, int from,
            Function<Bytes32, RetrieveRequest> build, Function<Response, T> check) {
        if (from >= nodes.size()) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        List<I2PDestination> batch = nodes.subList(from, Math.min(nodes.size(), from + RETRIEVE_PARALLEL));
        CompletableFuture<Optional<T>> found = new CompletableFuture<>();
        List<CompletableFuture<Response>> fs = new ArrayList<>();
        for (I2PDestination n : batch) {
            CompletableFuture<Response> f = askQuietly(n, build);
            f.thenAccept(r -> {
                T t = r == null ? null : check.apply(r);
                if (t != null) {
                    found.complete(Optional.of(t));
                }
            });
            fs.add(f);
        }
        CompletableFuture<Void> next = new CompletableFuture<>();
        Scheduler.Cancellable t = scheduler.schedule(config.findTimeout().toMillis(), () -> next.complete(null));
        CompletableFuture.allOf(fs.toArray(new CompletableFuture<?>[0])).thenRun(() -> {
            t.cancel();
            next.complete(null);
        });
        if (fs.size() > 1) {
            most(fs, List.of(), fs.size() - 1).thenRun(() -> next.complete(null));
        }
        next.thenRun(() -> {
            if (!found.isDone()) {
                firstValid(nodes, from + batch.size(), build, check).whenComplete((v, e) -> {
                    if (e != null) {
                        found.completeExceptionally(e);
                    } else if (v.isPresent()) {
                        found.complete(v);
                    } else {
                        // nothing further on: a slow answer from this batch may still come
                        CompletableFuture.allOf(fs.toArray(new CompletableFuture<?>[0]))
                                .whenComplete((x, y) -> found.complete(Optional.empty()));
                    }
                });
            }
        });
        found.whenComplete((v, e) -> t.cancel());
        return found;
    }

    /**
     * The results that are in within {@code findTimeout}, or all of them if
     * they come sooner; a missing one is {@code null}. The requests keep their
     * full timeout.
     */
    private <T> CompletableFuture<List<T>> within(List<CompletableFuture<T>> fs) {
        CompletableFuture<Void> due = new CompletableFuture<>();
        Scheduler.Cancellable t = scheduler.schedule(config.findTimeout().toMillis(), () -> due.complete(null));
        CompletableFuture.allOf(fs.toArray(new CompletableFuture<?>[0])).whenComplete((v, e) -> {
            t.cancel();
            due.complete(null);
        });
        return due.thenApply(v -> {
            List<T> out = new ArrayList<>();
            for (CompletableFuture<T> f : fs) {
                out.add(f.isDone() && !f.isCompletedExceptionally() ? f.join() : null);
            }
            return out;
        });
    }

    // ---- maintenance

    /**
     * Starts maintenance: replication soon after start and then every
     * {@code replicateInterval} (± jitter), bucket refresh checks every tenth
     * of {@code bucketRefresh}, and expiry every hour.
     */
    public synchronized void start() {
        long jitter = config.replicateJitter().toMillis();
        long first = jitter == 0 ? 0 : (long) (random.nextDouble() * jitter);
        schedule("replicate", first, this::replicateAndReschedule);
        schedule("refresh", config.bucketRefresh().toMillis() / 10, this::refreshAndReschedule);
        schedule("expire", 0, this::expireAndReschedule);
    }

    private synchronized void schedule(String kind, long delay, Runnable r) {
        if (!closed) {
            timers.put(kind, scheduler.schedule(delay, r));
        }
    }

    private void replicateAndReschedule() {
        replicateNow().whenComplete((r, e) -> {
            if (e != null) {
                LOG.log(Level.WARNING, "replication failed", e);
            }
            long base = config.replicateInterval().toMillis();
            long jitter = config.replicateJitter().toMillis();
            long delay = base + (jitter == 0 ? 0 : (long) ((random.nextDouble() * 2 - 1) * jitter));
            schedule("replicate", delay, this::replicateAndReschedule);
        });
    }

    /** Runs one replication pass now, unless one is running (then completes with {@code null}). */
    public CompletableFuture<Replicator.Result> replicateNow() {
        synchronized (this) {
            if (replicating || closed) {
                return CompletableFuture.completedFuture(null);
            }
            replicating = true;
        }
        return new Replicator(this, storage, scheduler, config, params).run().whenComplete((r, e) -> {
            synchronized (this) {
                replicating = false;
            }
        });
    }

    /** When the size of the network was last estimated. */
    private volatile long sampled;

    private void refreshAndReschedule() {
        long now = scheduler.now();
        boolean sample = !region.settled() || now - sampled >= config.bucketRefresh().toMillis();
        if (sample) {
            sampled = now;
        }
        (sample ? sampleNetwork() : CompletableFuture.<Void>completedFuture(null)).handle((v, e) -> null)
                .thenCompose(v -> refreshNow()).whenComplete((n, e) -> schedule("refresh", config.bucketRefresh().toMillis() / 10,
                this::refreshAndReschedule));
    }

    /**
     * Looks up a random key in every bucket and sibling section without a
     * lookup in the last {@code bucketRefresh} (spec 6.3), one after another.
     *
     * @return the number of lookups made
     */
    public CompletableFuture<Integer> refreshNow() {
        List<Bytes32> targets;
        synchronized (this) {
            if (refreshing || closed) {
                return CompletableFuture.completedFuture(0);
            }
            refreshing = true;
            targets = table.refreshTargets(scheduler.now(), config.bucketRefresh(), random);
        }
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (Bytes32 t : targets) {
            chain = chain.thenCompose(v -> findClosest(t)).thenApply(l -> null);
        }
        return chain.handle((v, e) -> {
            synchronized (this) {
                refreshing = false;
            }
            return targets.size();
        });
    }

    private void expireAndReschedule() {
        storage.expire(scheduler.now());
        schedule("expire", 3_600_000L, this::expireAndReschedule);
    }

    @Override
    public synchronized void close() {
        closed = true;
        for (Scheduler.Cancellable t : timers.values()) {
            t.cancel();
        }
        timers.clear();
    }
}
