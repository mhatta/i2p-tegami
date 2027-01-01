/*
 * Copyright (C) 2009  HungryHobo@mail.i2p
 * Copyright (C) 2026  Masayuki Hatta <mhatta@mhatta.org>
 *
 * This file is part of I2P-Tegami. It is derived from I2P-Bote.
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.comm.FindCloseNodes;
import i2p.tegami.protocol.comm.Response;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.PeerList;
import i2p.tegami.transport.Scheduler;

/**
 * The iterative closest-nodes lookup (spec 6.3): {@code F} requests to the
 * closest peers not yet asked, {@code alpha} at a time, until the {@code k}
 * closest nodes have answered and nobody closer is left to ask, or until the
 * lookup timeout. Derived from Bote's {@code ClosestNodesLookupTask}, rewritten
 * to run on callbacks instead of polling a thread every second.
 *
 * <p>It goes along up to {@link #PATHS} paths, as in S/Kademlia: each begins
 * with other nodes from the routing table, no node is asked for two of them,
 * and what a node answers counts for the path it was asked for. A hostile node
 * that names only its friends leads one path astray, and not the lookup. Each
 * path goes on until the {@code k} closest nodes that it knows have answered,
 * whoever asked them, so that where all are honest nobody is asked more than
 * in a single one. The result is the {@code k} closest of each path: more than
 * {@code k} nodes only if the paths do not agree.
 *
 * <p>The local node counts as a result, as in Bote. A peer that does not
 * answer is not asked again in the same lookup; with i2pd routers some first
 * contacts are lost (docs/milestones/m2.md), and asking another node is the
 * right response to that.
 *
 * <p>A request unanswered after {@code findTimeout}, or after twice the time
 * of the slowest answer once three have come, stops holding one of the
 * {@code alpha} slots, so a lookup does not wait the full request timeout
 * for each silent node; most of them have left. If its answer comes later
 * while the lookup still runs, it is used as usual. But while no node at all
 * has answered, the lookup waits for the slow ones: right after start, before
 * lease sets are known, every round trip can take longer than
 * {@code findTimeout}, and giving up then would find nobody. Once the first of
 * them answers, the others get one more {@code findTimeout}.
 */
final class NodeLookup {
    private final Bytes32 key;
    private final I2PDestination self;
    private final RoutingTable table;
    private final Asker asker;
    private final Scheduler scheduler;
    private final DhtConfig config;
    private final ProtocolParams params;
    /** The most paths. */
    static final int PATHS = 4;
    private final List<Path> paths = new ArrayList<>();
    /** The path whose turn it is to ask. */
    private int turn;
    /** All that are known and not asked yet. */
    private final Set<I2PDestination> candidates = new HashSet<>();
    private final Set<I2PDestination> responded = new HashSet<>();
    /** For which path each node was asked. */
    private final Map<I2PDestination, Path> askedFor = new HashMap<>();
    private final Set<I2PDestination> pending = new HashSet<>();
    private final Set<I2PDestination> failed = new HashSet<>();
    /** Asked, not answered within {@code findTimeout}, and no longer holding a slot. */
    private final Set<I2PDestination> slow = new HashSet<>();
    private final Map<I2PDestination, Scheduler.Cancellable> slowTimers = new HashMap<>();
    /** Whether any node has answered with a peer list. */
    private boolean heard;
    /** Until when slow requests are still waited for after a late first answer. */
    private long graceUntil = Long.MIN_VALUE;
    private final CompletableFuture<List<I2PDestination>> result = new CompletableFuture<>();
    private Scheduler.Cancellable timer;
    private int queries;
    /** When each node was asked. */
    private final java.util.Map<I2PDestination, Long> started = new java.util.HashMap<>();
    private int answers;
    /** The longest any of them took. */
    private long slowest;
    private boolean done;
    private boolean lockedTried;

    NodeLookup(Bytes32 key, I2PDestination self, RoutingTable table, Asker asker, Scheduler scheduler,
            DhtConfig config, ProtocolParams params) {
        this.key = key;
        this.self = self;
        this.table = table;
        this.asker = asker;
        this.scheduler = scheduler;
        this.config = config;
        this.params = params;
    }

    /** What one path knows. */
    private final class Path {
        final TreeSet<I2PDestination> known = new TreeSet<>(Distance.byDistanceTo(key));

        /** Whether its {@code k} closest have answered, and nobody closer is left to ask or being asked. */
        boolean found() {
            int n = 0;
            for (I2PDestination d : known) {
                if (responded.contains(d)) {
                    if (++n == config.k()) {
                        return true;
                    }
                } else if (candidates.contains(d) || pending.contains(d)) {
                    return false;
                }
            }
            return false;
        }

        /** Whether it knows nobody else to ask, and waits for none. */
        boolean exhausted() {
            return known.stream().noneMatch(d -> pending.contains(d)
                    || candidates.contains(d) && queries < config.maxLookupQueries());
        }

        I2PDestination next() {
            for (I2PDestination d : known) {
                if (candidates.contains(d)) {
                    return d;
                }
            }
            return null;
        }

        void learn(I2PDestination d) {
            if (table.isLeftOut(d)) {
                return;
            }
            known.add(d);
            if (!responded.contains(d) && !pending.contains(d) && !failed.contains(d) && !slow.contains(d)) {
                candidates.add(d);
            }
        }
    }

    /** Starts the lookup, seeded from the routing table and {@code extraSeeds}. */
    synchronized CompletableFuture<List<I2PDestination>> run(Collection<I2PDestination> extraSeeds) {
        responded.add(self);
        TreeSet<I2PDestination> seeds = new TreeSet<>(Distance.byDistanceTo(key));
        seeds.addAll(table.closest(key, Integer.MAX_VALUE, scheduler.now()));
        if (seeds.size() < config.alpha()) {
            seeds.addAll(locked()); // too few to do without the others
        }
        seeds.addAll(extraSeeds);
        seeds.remove(self);
        for (int i = 0; i < Math.max(1, Math.min(PATHS, seeds.size())); i++) {
            Path p = new Path();
            p.known.add(self);
            paths.add(p);
        }
        deal(seeds);
        timer = scheduler.schedule(config.lookupTimeout().toMillis(), this::timeout);
        step();
        return result;
    }

    private synchronized void timeout() {
        finish();
    }

    /** Gives each path some of {@code seeds}, near and far ones. */
    private void deal(Collection<I2PDestination> seeds) {
        int i = 0;
        for (I2PDestination d : seeds) {
            paths.get(i++ % paths.size()).learn(d);
        }
    }

    /**
     * Peers that are left alone for some minutes because an answer of theirs
     * did not come. I2P loses datagrams, so it says little: when many
     * requests were sent at once, that can be nearly all of them.
     */
    private List<I2PDestination> locked() {
        lockedTried = true;
        return table.peers().stream().map(Peer::destination).filter(d -> !askedFor.containsKey(d)).collect(Collectors.toList());
    }

    private void step() {
        if (done) {
            return;
        }
        if (!heard && !lockedTried && pending.isEmpty() && candidates.isEmpty()) {
            deal(locked()); // nobody has answered so far, but there are others
        }
        if (isDone()) {
            finish();
            return;
        }
        while (!done && pending.size() < config.alpha() && !candidates.isEmpty()
                && queries < config.maxLookupQueries()) {
            Path p = null;
            I2PDestination d = null;
            for (int i = 0; i < paths.size() && d == null; i++) {
                p = paths.get(turn++ % paths.size());
                d = p.found() ? null : p.next();
            }
            if (d == null) {
                break; // those that are left are of no use to any path
            }
            I2PDestination to = d;
            candidates.remove(d);
            askedFor.put(d, p);
            pending.add(d);
            queries++;
            started.put(d, scheduler.now());
            slowTimers.put(d, scheduler.schedule(patience(), () -> onSlow(to)));
            asker.ask(d, cid -> new FindCloseNodes(cid, key)).whenComplete((r, e) -> onResult(to, r, e));
        }
        if (!done && pending.isEmpty() && !waitingForSlow()) {
            finish();
        }
    }

    /** Answers after which a lookup knows how long one takes. */
    private static final int ENOUGH_ANSWERS = 3;
    /** The least time a node gets to answer, however fast the others were. */
    static final long MIN_PATIENCE_MS = 3_000;

    /**
     * How long a node may take before the next is asked instead: twice as long
     * as the slowest of those that answered, and never more than
     * {@code findTimeout}. A late answer is still used.
     */
    private long patience() {
        long most = config.findTimeout().toMillis();
        return answers < ENOUGH_ANSWERS ? most : Math.min(most, Math.max(MIN_PATIENCE_MS, 2 * slowest));
    }

    /** Applies {@link #patience} to the requests under way. */
    private void hurry() {
        long now = scheduler.now();
        for (I2PDestination d : pending) {
            Scheduler.Cancellable t = slowTimers.remove(d);
            if (t != null) {
                t.cancel();
            }
            slowTimers.put(d, scheduler.schedule(Math.max(0, started.get(d) + patience() - now), () -> onSlow(d)));
        }
    }

    /** Slow requests that are still waited for: nobody has answered, or the first answer came late. */
    private boolean waitingForSlow() {
        return !slow.isEmpty() && (!heard || scheduler.now() < graceUntil);
    }

    private synchronized void afterGrace() {
        step();
    }

    private synchronized void onSlow(I2PDestination d) {
        slowTimers.remove(d);
        if (done || !pending.remove(d)) {
            return;
        }
        slow.add(d);
        step();
    }

    private synchronized void onResult(I2PDestination from, Response r, Throwable e) {
        if (done) {
            return;
        }
        if (pending.remove(from)) {
            Scheduler.Cancellable t = slowTimers.remove(from);
            if (t != null) {
                t.cancel();
            }
        } else if (!slow.remove(from)) {
            return;
        }
        if (e == null) {
            answers++;
            slowest = Math.max(slowest, scheduler.now() - started.get(from));
            if (answers >= ENOUGH_ANSWERS) {
                hurry();
            }
        }
        PeerList list = e == null ? peerList(r) : null;
        if (list == null) {
            failed.add(from);
        } else {
            responded.add(from);
            if (!heard && !slow.isEmpty()) {
                long grace = config.findTimeout().toMillis();
                graceUntil = scheduler.now() + grace;
                scheduler.schedule(grace, this::afterGrace);
            }
            heard = true;
            for (PeerList.Peer p : list.peers()) {
                I2PDestination d = p.destination();
                if (!d.equals(self)) {
                    askedFor.get(from).learn(d);
                }
            }
        }
        step();
    }

    private PeerList peerList(Response r) {
        if (r.status() != Status.SUCCESS) {
            return null;
        }
        try {
            DataPacket p = r.dataPacket(params);
            return p instanceof PeerList l ? l : null;
        } catch (MalformedPacketException ex) {
            return null;
        }
    }

    /**
     * Done when each path has found its {@code k} closest nodes or knows
     * nobody else to ask. A path that runs out does not hold up the others.
     */
    private boolean isDone() {
        boolean found = false;
        for (Path p : paths) {
            if (p.found()) {
                found = true;
            } else if (!p.exhausted()) {
                return false;
            }
        }
        return found || pending.isEmpty() && !waitingForSlow();
    }

    private void finish() {
        if (done) {
            return;
        }
        done = true;
        if (timer != null) {
            timer.cancel();
        }
        for (Scheduler.Cancellable t : slowTimers.values()) {
            t.cancel();
        }
        slowTimers.clear();
        TreeSet<I2PDestination> all = new TreeSet<>(Distance.byDistanceTo(key));
        all.addAll(responded);
        // each path that found its k closest wants them in; a path that ran out knows perhaps only nodes that are far
        TreeSet<I2PDestination> out = new TreeSet<>(Distance.byDistanceTo(key));
        for (Path p : paths) {
            if (p.found()) {
                p.known.stream().filter(responded::contains).limit(config.k()).forEach(out::add);
            }
        }
        all.stream().limit(config.k()).forEach(out::add);
        table.lookupDone(key, scheduler.now());
        result.complete(new ArrayList<>(out));
    }
}
