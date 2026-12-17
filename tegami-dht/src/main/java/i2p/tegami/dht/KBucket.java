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
import java.util.ArrayList;
import java.util.List;

import i2p.tegami.protocol.I2PDestination;

/**
 * A k-bucket: up to {@code k} peers whose IDs fall in {@code [start, end)},
 * most recently seen first, and a replacement cache of the same size for
 * peers that did not fit. Derived from Bote's {@code KBucket} and
 * {@code AbstractBucket}.
 *
 * <p>Unlike Bote, a removed peer is replaced from the cache at once (Bote
 * left this as a TODO). Not thread safe: {@link RoutingTable} guards it.
 */
final class KBucket {
    private final int capacity;
    private final BigInteger start;
    private BigInteger end;
    private final List<Peer> peers = new ArrayList<>();
    private final List<Peer> replacements = new ArrayList<>();
    private long lastLookup;

    KBucket(int capacity, BigInteger start, BigInteger end, long lastLookup) {
        this.capacity = capacity;
        this.start = start;
        this.end = end;
        this.lastLookup = lastLookup;
    }

    BigInteger start() {
        return start;
    }

    BigInteger end() {
        return end;
    }

    boolean rangeContains(BigInteger id) {
        return start.compareTo(id) <= 0 && id.compareTo(end) < 0;
    }

    List<Peer> peers() {
        return peers;
    }

    List<Peer> replacements() {
        return replacements;
    }

    boolean isFull() {
        return peers.size() >= capacity;
    }

    Peer get(I2PDestination d) {
        for (Peer p : peers) {
            if (p.destination().equals(d)) {
                return p;
            }
        }
        return null;
    }

    Peer getReplacement(I2PDestination d) {
        for (Peer p : replacements) {
            if (p.destination().equals(d)) {
                return p;
            }
        }
        return null;
    }

    /** Moves a known peer to the front (most recently seen). */
    void touch(Peer p) {
        if (peers.remove(p)) {
            peers.add(0, p);
        } else if (replacements.remove(p)) {
            replacements.add(0, p);
        }
    }

    /** Adds a peer that is not in this bucket; into the cache if the bucket is full. */
    void add(Peer p) {
        if (!isFull()) {
            peers.add(0, p);
            return;
        }
        replacements.add(0, p);
        while (replacements.size() > capacity) {
            replacements.remove(replacements.size() - 1);
        }
    }

    /** Removes a peer and, if it was in the bucket proper, promotes the most recent replacement. */
    boolean remove(I2PDestination d) {
        Peer p = get(d);
        if (p != null) {
            peers.remove(p);
            if (!replacements.isEmpty()) {
                peers.add(replacements.remove(0));
            }
            return true;
        }
        Peer r = getReplacement(d);
        return r != null && replacements.remove(r);
    }

    /**
     * Splits the range in two halves. This bucket keeps the lower half; the
     * returned bucket gets the upper half and the peers that belong there.
     */
    KBucket split() {
        BigInteger pivot = start.add(end).shiftRight(1);
        KBucket upper = new KBucket(capacity, pivot, end, lastLookup);
        end = pivot;
        List<Peer> all = new ArrayList<>(peers);
        all.addAll(replacements);
        peers.clear();
        replacements.clear();
        // add the least recent first, so that the order is kept
        for (int i = all.size() - 1; i >= 0; i--) {
            Peer p = all.get(i);
            (rangeContains(Distance.value(p.id())) ? this : upper).add(p);
        }
        return upper;
    }

    long lastLookup() {
        return lastLookup;
    }

    void setLastLookup(long time) {
        lastLookup = time;
    }
}
