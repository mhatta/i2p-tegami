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

import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;

/**
 * The routing table: k-buckets plus the S/Kademlia sibling list (spec 6.3).
 * Derived from Bote's {@code BucketManager}.
 *
 * <p>A new peer goes into the sibling list if it is among the
 * {@code siblings} closest to the local node, otherwise into the k-bucket for
 * its ID. Changes from Bote:
 * <ul>
 * <li>Only the bucket whose range contains the local ID is split, as in
 * Kademlia. Bote split any full bucket, so its table grew without bound;
 * here peers far away are limited to {@code k} per bucket plus a
 * replacement cache of the same size.</li>
 * <li>A peer is removed after {@code maxFailures} unanswered requests in a
 * row (spec 6.3, pending); before that it is locked with Bote's backoff.
 * But while the table holds no more than {@code k} peers, a failing peer is
 * kept (locked) unless it has not been heard from for {@link #STALE_MS}: on a
 * small network every peer may be the only one that holds a packet, and a
 * congested link should not leave the node alone.</li>
 * <li>Lookups start from unlocked peers; if every peer is locked, from the
 * locked ones rather than from nobody.</li>
 * <li>Time comes from the caller, so the table works in virtual time.</li>
 * </ul>
 * All methods are synchronized.
 */
public final class RoutingTable {
    /** A failing peer not heard from for this long is removed even from a small table. */
    public static final long STALE_MS = 24 * 3_600_000L;

    private final I2PDestination local;
    private final Bytes32 localId;
    private final BigInteger localValue;
    private final DhtConfig config;
    private final List<KBucket> buckets = new ArrayList<>();
    private final SiblingList siblings;

    public RoutingTable(I2PDestination local, DhtConfig config, long now) {
        this.local = local;
        this.localId = local.nodeId();
        this.localValue = Distance.value(localId);
        this.config = config;
        buckets.add(new KBucket(config.k(), BigInteger.ZERO, Distance.KEY_SPACE, now));
        siblings = new SiblingList(localId, config.siblings(), config.k(), now);
    }

    private volatile java.util.Set<String> leftOut = java.util.Set.of();
    private final java.util.Set<String> metLeftOut = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Never takes in the nodes with these {@code .b32.i2p} names; for measurements only ({@link Probe}). */
    synchronized void leaveOut(java.util.Collection<String> names) {
        leftOut = java.util.Set.copyOf(names);
        // one may have been heard from already
        for (Peer p : peers()) {
            if (isLeftOut(p.destination())) {
                remove(p.destination());
            }
        }
    }

    boolean isLeftOut(I2PDestination d) {
        if (leftOut.isEmpty()) {
            return false;
        }
        String name = d.b32();
        if (!leftOut.contains(name)) {
            return false;
        }
        metLeftOut.add(name);
        return true;
    }

    /** The names for which {@link #isLeftOut} was ever true. */
    java.util.Set<String> metLeftOut() {
        return java.util.Set.copyOf(metLeftOut);
    }

    public I2PDestination local() {
        return local;
    }

    /** Records that a peer was heard from; adds it if it is new. */
    public synchronized void seen(I2PDestination d, long now) {
        Peer p = find(d);
        if (p != null) {
            p.seen(now);
            touch(p);
        } else if (!d.equals(local) && !isLeftOut(d)) {
            insert(new Peer(d, now));
        }
    }

    /** Records an answer to a request: the peer is alive and unlocked. */
    public synchronized void responded(I2PDestination d, long now) {
        seen(d, now);
        Peer p = find(d);
        if (p != null) {
            p.responded(now);
        }
    }

    /**
     * Records an unanswered request.
     *
     * @return whether the peer was removed
     */
    public synchronized boolean noResponse(I2PDestination d, long now) {
        Peer p = find(d);
        if (p == null) {
            return false;
        }
        p.noResponse(now);
        if (p.failures() >= config.maxFailures()
                && (size() > config.k() || now - p.lastSeen() > STALE_MS)) {
            remove(d);
            return true;
        }
        return false;
    }

    public synchronized void remove(I2PDestination d) {
        if (siblings.remove(d)) {
            refillSiblings();
        } else {
            bucketFor(d.nodeId()).remove(d);
        }
    }

    public synchronized boolean contains(I2PDestination d) {
        return find(d) != null;
    }

    /** All peers in the buckets and the sibling list (not the replacement caches). */
    public synchronized List<Peer> peers() {
        List<Peer> all = new ArrayList<>(siblings.peers());
        for (KBucket b : buckets) {
            all.addAll(b.peers());
        }
        return all;
    }

    public synchronized int size() {
        int n = siblings.peers().size();
        for (KBucket b : buckets) {
            n += b.peers().size();
        }
        return n;
    }

    synchronized int bucketCount() {
        return buckets.size();
    }

    synchronized List<Peer> siblingPeers() {
        return new ArrayList<>(siblings.peers());
    }

    /**
     * Up to {@code count} unlocked peers closest to {@code key}, closest
     * first; if every peer is locked, the locked ones.
     */
    public synchronized List<I2PDestination> closest(Bytes32 key, int count, long now) {
        List<I2PDestination> out = new ArrayList<>();
        List<I2PDestination> locked = new ArrayList<>();
        for (Peer p : peers()) {
            (p.isLocked(now) ? locked : out).add(p.destination());
        }
        if (out.isEmpty()) {
            out = locked;
        }
        out.sort(Distance.byDistanceTo(key));
        return out.size() <= count ? out : new ArrayList<>(out.subList(0, count));
    }

    /**
     * Peers that answer reliably, for an A request (spec 8.2): unlocked, no
     * recent failure, most recently seen first.
     */
    public synchronized List<I2PDestination> reachable(int count, long now) {
        List<Peer> ps = new ArrayList<>();
        for (Peer p : peers()) {
            if (!p.isLocked(now) && p.failures() == 0) {
                ps.add(p);
            }
        }
        ps.sort(Comparator.comparingLong(Peer::lastSeen).reversed());
        List<I2PDestination> out = new ArrayList<>();
        for (int i = 0; i < ps.size() && i < count; i++) {
            out.add(ps.get(i).destination());
        }
        return out;
    }

    /** Notes that a lookup for {@code key} has just run, for bucket refresh. */
    public synchronized void lookupDone(Bytes32 key, long now) {
        BigInteger v = Distance.value(key);
        bucketFor(key).setLastLookup(now);
        siblings.setLookup(v, now);
    }

    /**
     * Random keys in every bucket and sibling section that has seen no lookup
     * for {@code interval} (spec 6.3: one hour). Looking them up refreshes the
     * table.
     */
    public synchronized List<Bytes32> refreshTargets(long now, Duration interval, Random random) {
        List<Bytes32> out = new ArrayList<>();
        long limit = now - interval.toMillis();
        for (KBucket b : buckets) {
            if (b.lastLookup() <= limit) {
                out.add(randomIn(b.start(), b.end(), random));
            }
        }
        BigInteger[][] sections = siblings.sections();
        for (int i = 0; i < sections.length; i++) {
            if (siblings.sectionLookup(i) <= limit && sections[i][0].compareTo(sections[i][1]) < 0) {
                out.add(randomIn(sections[i][0], sections[i][1], random));
            }
        }
        return out;
    }

    private static Bytes32 randomIn(BigInteger start, BigInteger end, Random random) {
        BigInteger span = end.subtract(start);
        BigInteger r;
        do {
            r = new BigInteger(span.bitLength(), random);
        } while (r.compareTo(span) >= 0);
        return Distance.key(start.add(r));
    }

    private Peer find(I2PDestination d) {
        Peer p = siblings.get(d);
        if (p != null) {
            return p;
        }
        KBucket b = bucketFor(d.nodeId());
        p = b.get(d);
        return p != null ? p : b.getReplacement(d);
    }

    private void touch(Peer p) {
        if (siblings.get(p.destination()) == null) {
            bucketFor(p.id()).touch(p);
        }
    }

    private void insert(Peer p) {
        Peer out = siblings.add(p);
        if (out != null) {
            addToBucket(out);
        }
    }

    private void addToBucket(Peer p) {
        KBucket b = bucketFor(p.id());
        // Kademlia: split only the bucket that covers the local ID
        while (b.isFull() && b.rangeContains(localValue)
                && b.end().subtract(b.start()).compareTo(BigInteger.ONE) > 0) {
            int i = buckets.indexOf(b);
            buckets.add(i + 1, b.split());
            b = bucketFor(p.id());
        }
        b.add(p);
    }

    /** Moves the closest bucket peers into the sibling list until it is full. */
    private void refillSiblings() {
        while (!siblings.isFull()) {
            Peer best = null;
            KBucket from = null;
            for (KBucket b : buckets) {
                for (Peer p : b.peers()) {
                    if (best == null || Distance.compare(localId, p.id(), best.id()) < 0) {
                        best = p;
                        from = b;
                    }
                }
            }
            if (best == null) {
                return;
            }
            from.remove(best.destination());
            siblings.add(best);
        }
    }

    private KBucket bucketFor(Bytes32 id) {
        BigInteger v = Distance.value(id);
        int lo = 0;
        int hi = buckets.size() - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            KBucket b = buckets.get(mid);
            if (v.compareTo(b.start()) < 0) {
                hi = mid - 1;
            } else if (v.compareTo(b.end()) >= 0) {
                lo = mid + 1;
            } else {
                return b;
            }
        }
        return buckets.get(lo);
    }
}
