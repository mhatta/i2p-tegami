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

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.InvalidPacketException;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.comm.CommPacket;
import i2p.tegami.protocol.comm.FetchRequest;
import i2p.tegami.protocol.comm.RelayRequest;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.protocol.data.IndexCursor;
import i2p.tegami.protocol.data.NodeRecord;
import i2p.tegami.protocol.relay.RelayLayer;
import i2p.tegami.protocol.relay.ReturnData;
import i2p.tegami.protocol.relay.ReturnHop;
import i2p.tegami.protocol.relay.ReturnPath;
import i2p.tegami.transport.Futures;

/**
 * Sending requests through relays (spec 9.3): picks relays at random from
 * the routing table, evenly (not favouring the built-in nodes), never one
 * twice in a path; wraps a request in one layer per relay; and, for a
 * fetch, builds the return path and waits for the {@code K}. The fetch node
 * is never on the return path: the last relay there knows who asked, and
 * the fetch node knows for what. The node
 * records of the candidates are fetched with {@code O} and kept until they
 * are about to expire, in a file, too.
 */
public final class Relays {
    private static final Logger LOG = Logger.getLogger(Relays.class.getName());

    /**
     * @param sendHops     relays for a store or a deletion ({@code N_RELAY})
     * @param fetchHops    relays to the fetch node, which is the last of them
     * @param returnHops   relays of the return path
     * @param sendDelay    the longest delay at each relay of a store, in seconds
     * @param fetchDelay   the longest delay at each relay of a fetch, there and back, in seconds
     * @param timeoutMillis how long a fetch waits for its answer
     */
    public record Settings(int sendHops, int fetchHops, int returnHops, int sendDelay, int fetchDelay,
            long timeoutMillis) {
        /** Two relays each way: no relay sees both who asks and what (spec 9.3). */
        public static final Settings DEFAULT = new Settings(2, 2, 2, 5, 1, 90_000);

        public Settings {
            if (sendHops < 1 || fetchHops < 1 || returnHops < 1 || sendHops > 4 || fetchHops > 4
                    || returnHops > 4 || sendDelay < 0 || fetchDelay < 0) {
                throw new IllegalArgumentException("bad relay settings");
            }
        }

        /** Relays to know before they are used: enough for the longest path. */
        public int needed() {
            return Math.max(sendHops, Math.max(fetchHops, returnHops + 1));
        }
    }

    /** No relays to use: too few nodes are known that relay. */
    public static final class NoRelaysException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        NoRelaysException(String m) {
            super(m);
        }
    }

    /** How long before its end a node record is no longer used. */
    static final long RECORD_MARGIN_MILLIS = 3_600_000L;
    /** How many peers are asked for their record at a time. */
    static final int REFRESH_BATCH = 16;
    /**
     * How long a peer that gave no record is left alone: this long at first,
     * then twice as long, up to {@link #ASK_AGAIN_MAX_MILLIS}. It may not
     * relay, or not be there, or the datagram was lost; with few nodes, each
     * relay counts.
     */
    static final long ASK_AGAIN_MILLIS = 120_000L;
    static final long ASK_AGAIN_MAX_MILLIS = 960_000L;
    /**
     * How many requests in a row a relay may leave unanswered. I2P loses
     * datagrams, so one says little.
     */
    static final int MAX_MISSES = 3;

    private final DhtNode dht;
    private final Settings settings;
    private final SecureRandom random;
    private final Map<I2PDestination, NodeRecord> records;
    /** The peers that gave no record so far, and when to ask them again. */
    private final Map<I2PDestination, Asked> asked;
    /** Requests in a row that a relay did not take. */
    private final Map<I2PDestination, Integer> misses;
    /** The ML-DSA keys that nodes are known by. */
    private final NodeKeyPins pins;

    private record Asked(int times, long again) {
    }

    /** The most node records that are kept in the file. */
    static final int MAX_KEPT = 200;
    private static final byte[] MAGIC = {'T', 'G', 'r', 'r', 1};
    private final Path file;
    /** Whether {@link #records} has what is not in the file. */
    private boolean changed;

    public Relays(DhtNode dht, Settings settings, SecureRandom random) {
        this(dht, settings, random, null, null);
    }

    /**
     * @param file where the node records are kept, so that relays are known
     *     from the start: they are asked for one by one, and until then mail
     *     would be looked for without relays each time the program starts;
     *     {@code null} to keep them in memory only
     * @param keys  where the keys of relays are kept, which stay when the records
     *     have run out; {@code null} to keep them in memory only
     */
    public Relays(DhtNode dht, Settings settings, SecureRandom random, Path file, Path keys) {
        this.dht = dht;
        this.settings = settings;
        this.random = random;
        this.file = file;
        this.records = new ConcurrentHashMap<>();
        this.asked = new ConcurrentHashMap<>();
        this.misses = new ConcurrentHashMap<>();
        this.pins = new NodeKeyPins(keys);
        load();
    }

    /**
     * Sets the ML-DSA keys that are known beforehand, {@code NKH} by node ID,
     * and forgets the records of these nodes that have others.
     */
    void setKnownKeys(Map<Bytes32, Bytes32> keys) {
        pins.setBuiltin(keys);
        long now = dht.scheduler().now();
        records.values().removeIf(r -> keys.containsKey(r.nodeId()) && !pins.accept(r, now));
    }

    private void load() {
        if (file == null || !Files.exists(file)) {
            return;
        }
        long now = dht.scheduler().now();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            byte[] magic = new byte[MAGIC.length];
            in.readFully(magic);
            if (!Arrays.equals(magic, MAGIC)) {
                throw new IOException("not a file of node records");
            }
            int n = in.readUnsignedShort();
            for (int i = 0; i < n; i++) {
                byte[] b = new byte[in.readUnsignedShort()];
                in.readFully(b);
                NodeRecord r = NodeRecord.decode(b);
                try {
                    r.verify(now);
                    if (!r.destination().equals(dht.localDestination()) && pins.accept(r, now)) {
                        records.put(r.destination(), r);
                    }
                } catch (InvalidPacketException e) {
                    LOG.log(Level.FINE, "a node record ran out", e);
                }
            }
        } catch (IOException | MalformedPacketException e) {
            LOG.log(Level.WARNING, "cannot read " + file + "; relays are looked for anew: " + e.getMessage());
        }
    }

    /** Writes the known records, if there are new ones. */
    private synchronized void save() {
        if (file == null || !changed) {
            return;
        }
        changed = false;
        List<NodeRecord> all = new ArrayList<>(records.values());
        Collections.shuffle(all, random);
        all = all.subList(0, Math.min(MAX_KEPT, all.size()));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.write(MAGIC);
            out.writeShort(all.size());
            for (NodeRecord r : all) {
                byte[] b = r.encode();
                out.writeShort(b.length);
                out.write(b);
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(tmp, bytes.toByteArray());
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOG.log(Level.WARNING, "cannot save the node records: " + e.getMessage());
        }
    }

    private synchronized void learnt(NodeRecord r) {
        if (!pins.accept(r, dht.scheduler().now())) {
            return; // asked again, less and less often: the true one may answer next time
        }
        records.put(r.destination(), r);
        asked.remove(r.destination());
        changed = true;
    }

    /** The relays whose records are at hand, whether they are there now or not. */
    List<I2PDestination> destinations() {
        return new ArrayList<>(records.keySet());
    }

    public Settings settings() {
        return settings;
    }

    /** The same relays with other paths, for measurements: what one of the two learns about a relay, both know. */
    Relays with(Settings other) {
        return new Relays(this, other);
    }

    private Relays(Relays r, Settings settings) {
        this.dht = r.dht;
        this.settings = settings;
        this.random = r.random;
        this.file = null;
        this.records = r.records;
        this.asked = r.asked;
        this.misses = r.misses;
        this.pins = r.pins;
    }

    /**
     * Asks peers of the routing table whose node records are not known for
     * them; to be called every {@link #ASK_AGAIN_MILLIS}. The peers that the
     * table leaves alone after a lost answer are asked, too, though last: on
     * a small network they may be half of the relays there are.
     */
    public CompletableFuture<Void> refresh() {
        long now = dht.scheduler().now();
        records.values().removeIf(r -> r.until() - RECORD_MARGIN_MILLIS <= now);
        misses.keySet().retainAll(records.keySet());
        List<Peer> peers = dht.routingTable().peers();
        Set<I2PDestination> there = new HashSet<>();
        peers.forEach(p -> there.add(p.destination()));
        asked.keySet().retainAll(there);
        peers.sort(Comparator.comparing((Peer p) -> p.isLocked(now))
                .thenComparing(Comparator.comparingLong(Peer::lastSeen).reversed()));
        List<CompletableFuture<?>> fs = new ArrayList<>();
        for (Peer p : peers) {
            I2PDestination d = p.destination();
            Asked before = asked.get(d);
            if (records.containsKey(d) || before != null && now < before.again()) {
                continue;
            }
            if (fs.size() >= REFRESH_BATCH) {
                break;
            }
            int times = before == null ? 1 : before.times() + 1;
            // a little less, or the next call would come just too early
            asked.put(d, new Asked(times, now + Math.min(ASK_AGAIN_MAX_MILLIS, ASK_AGAIN_MILLIS << Math.min(times - 1, 8))
                    - ASK_AGAIN_MILLIS / 4));
            fs.add(dht.nodeRecordOf(d).thenAccept(o -> o.ifPresent(this::learnt)));
        }
        return CompletableFuture.allOf(fs.toArray(new CompletableFuture<?>[0])).thenRun(() -> {
            save();
            pins.save();
        });
    }

    /** Known relays now. */
    public int known() {
        long now = dht.scheduler().now();
        int n = 0;
        for (NodeRecord r : records.values()) {
            if (r.until() - RECORD_MARGIN_MILLIS > now && dht.routingTable().contains(r.destination())) {
                n++;
            }
        }
        return n;
    }

    /** Whether there are enough relays for every path. */
    public boolean ready() {
        return known() >= settings.needed();
    }

    /**
     * The way there and the way back of a fetch, from relays in random
     * order. The fetch node (the last there) is on neither way otherwise.
     * With few relays the others are used both ways, first the one that
     * learns who asks in any case.
     */
    static <T> List<List<T>> paths(List<T> all, int there, int back) {
        T fetchNode = all.get(0);
        List<T> b = new ArrayList<>(all.subList(1, 1 + back));
        List<T> others = new ArrayList<>(all.subList(1 + back, all.size()));
        for (int i = b.size() - 1; i >= 0; i--) {
            others.add(b.get(i));
        }
        List<T> t = new ArrayList<>(others.subList(0, there - 1));
        t.add(fetchNode);
        return List.of(t, b);
    }

    private List<NodeRecord> pick(int n) {
        return pick(n, n);
    }

    /**
     * At least {@code n} relays, at most {@code most}, in random order, but
     * first those that took the last request.
     */
    private List<NodeRecord> pick(int n, int most) {
        return pick(n, most, Set.of());
    }

    /** @param last relays to take only if there are too few others */
    private List<NodeRecord> pick(int n, int most, Set<I2PDestination> last) {
        long now = dht.scheduler().now();
        List<NodeRecord> all = new ArrayList<>();
        for (NodeRecord r : records.values()) {
            if (r.until() - RECORD_MARGIN_MILLIS > now && dht.routingTable().contains(r.destination())) {
                all.add(r);
            }
        }
        if (all.size() < n) {
            throw new NoRelaysException("only " + all.size() + " relays known, " + n + " needed");
        }
        Collections.shuffle(all, random);
        all.sort(Comparator.comparing((NodeRecord r) -> last.contains(r.destination()))
                .thenComparing(r -> misses.containsKey(r.destination())));
        return new ArrayList<>(all.subList(0, Math.min(most, all.size())));
    }

    private long delay(int max) {
        return max == 0 ? 0 : random.nextInt(max + 1);
    }

    /** Sends {@code action} (S, D, X or G) through {@code hops} relays; done when the first relay took it. */
    CompletableFuture<Void> send(CommPacket action, int hops, int maxDelay) {
        try {
            return send(action, pick(hops), maxDelay);
        } catch (NoRelaysException e) {
            return Futures.failed(e);
        }
    }

    private CompletableFuture<Void> send(CommPacket action, List<NodeRecord> path, int maxDelay) {
        RelayRequest r = null;
        for (int i = path.size() - 1; i >= 0; i--) {
            RelayLayer layer = i == path.size() - 1
                    ? RelayLayer.execute(delay(maxDelay), action)
                    : RelayLayer.forward(delay(maxDelay), path.get(i + 1).destination(), r);
            r = RelayRequest.unpadded(Bytes32.random(random), layer.seal(path.get(i).relayKemPublicKey(), random));
        }
        RelayRequest outer = r;
        return dht.handOn(path.get(0).destination(), cid -> outer.repadded(cid, dht.params(), random))
                .thenApply(resp -> {
                    I2PDestination first = path.get(0).destination();
                    // status 7: it has the packet already, and only its first answer was lost
                    if (resp == null || resp.status() != Status.SUCCESS && resp.status() != Status.DUPLICATE) {
                        if (resp == null) {
                            if (misses.merge(first, 1, Integer::sum) >= MAX_MISSES) {
                                drop(first);
                            }
                        } else if (resp.status() != Status.RATE_LIMITED) { // a busy relay stays known
                            drop(first);
                        }
                        throw new NoRelaysException("the first relay did not take the request");
                    }
                    misses.remove(first);
                    return null;
                });
    }

    /** Forgets a relay, until it is asked for its record again. */
    private void drop(I2PDestination d) {
        records.remove(d);
        misses.remove(d);
        asked.put(d, new Asked(1, dht.scheduler().now() + ASK_AGAIN_MILLIS / 4));
    }

    /** Sends a store or a deletion through relays. */
    public CompletableFuture<Void> send(CommPacket action) {
        return send(action, settings.sendHops(), settings.sendDelay());
    }

    /** As {@link #send(CommPacket)}, but through others than those in {@code used}, if there are enough; adds those it takes. */
    CompletableFuture<Void> send(CommPacket action, Set<I2PDestination> used) {
        List<NodeRecord> path;
        try {
            path = pick(settings.sendHops(), settings.sendHops(), used);
        } catch (NoRelaysException e) {
            return Futures.failed(e);
        }
        path.forEach(r -> used.add(r.destination()));
        return send(action, path, settings.sendDelay());
    }

    /**
     * Fetches through relays: {status, payload} from the fetch node's
     * {@link ReturnData}.
     */
    public CompletableFuture<Object[]> fetch(byte dataType, Bytes32 key, int minPow, IndexCursor after) {
        List<NodeRecord> all;
        try {
            all = pick(Math.max(settings.returnHops() + 1, settings.fetchHops()), Integer.MAX_VALUE);
        } catch (NoRelaysException e) {
            return Futures.failed(e);
        }
        List<List<NodeRecord>> paths = paths(all, settings.fetchHops(), settings.returnHops());
        List<NodeRecord> there = paths.get(0);
        List<NodeRecord> back = paths.get(1);
        List<byte[]> keys = new ArrayList<>();
        List<ReturnPath.Leg> legs = new ArrayList<>();
        for (int i = 0; i < back.size(); i++) {
            byte[] k = new byte[ReturnHop.KEY_SIZE];
            random.nextBytes(k);
            keys.add(k);
            boolean last = i == back.size() - 1;
            I2PDestination next = last ? dht.localDestination() : back.get(i + 1).destination();
            legs.add(new ReturnPath.Leg(back.get(i).relayKemPublicKey(),
                    new ReturnHop(last, next, k, delay(settings.fetchDelay()))));
        }
        byte[] ret = ReturnPath.build(legs, dht.params(), random);
        FetchRequest g = new FetchRequest(Bytes32.random(random), dataType, key, minPow,
                after == null ? IndexCursor.START : after, back.get(0).destination(), ret);
        CompletableFuture<byte[]> answer = new CompletableFuture<>();
        dht.relayService().expect(keys, answer);
        dht.scheduler().schedule(settings.timeoutMillis(),
                () -> answer.completeExceptionally(new NoRelaysException("no answer through the relays")));
        send(g, there, settings.fetchDelay()).whenComplete((v, e) -> {
            if (e != null) {
                answer.completeExceptionally(e);
            }
        });
        return answer.thenApply(plain -> {
            try {
                return ReturnData.decode(plain);
            } catch (MalformedPacketException e) {
                throw new NoRelaysException("a malformed answer: " + e.getMessage());
            }
        });
    }
}
