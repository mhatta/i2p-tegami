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

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;

/**
 * The S/Kademlia sibling list: the {@code capacity} peers closest to the
 * local node, sorted by distance, closest first. Derived from Bote's
 * {@code SBucket}, including the sections used for refreshing it.
 * Not thread safe: {@link RoutingTable} guards it.
 */
final class SiblingList {
    private final Bytes32 local;
    private final int capacity;
    private final List<Peer> peers = new ArrayList<>();
    private final long[] sectionLookups;

    SiblingList(Bytes32 local, int capacity, int k, long now) {
        this.local = local;
        this.capacity = capacity;
        this.sectionLookups = new long[(capacity - 1) / k + 1];
        java.util.Arrays.fill(sectionLookups, now);
    }

    List<Peer> peers() {
        return peers;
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

    /**
     * Inserts a peer that is not in the list yet.
     *
     * @return {@code null} if it was added and nothing had to go; the farthest
     *         sibling if it was pushed out; or {@code p} itself if the list is
     *         full and {@code p} is farther than every sibling
     */
    Peer add(Peer p) {
        int i = 0;
        while (i < peers.size() && Distance.compare(local, peers.get(i).id(), p.id()) < 0) {
            i++;
        }
        if (!isFull()) {
            peers.add(i, p);
            return null;
        }
        if (i >= peers.size()) {
            return p;
        }
        peers.add(i, p);
        return peers.remove(peers.size() - 1);
    }

    boolean remove(I2PDestination d) {
        Peer p = get(d);
        return p != null && peers.remove(p);
    }

    /**
     * Divides the ID range spanned by the siblings into equal sections, one per
     * {@code k} siblings, as Bote does. With fewer than two siblings the whole
     * key space is one range.
     */
    BigInteger[][] sections() {
        BigInteger min;
        BigInteger max;
        if (peers.size() < 2) {
            min = BigInteger.ZERO;
            max = Distance.KEY_SPACE.subtract(BigInteger.ONE);
        } else {
            min = Distance.KEY_SPACE;
            max = BigInteger.ZERO;
            for (Peer p : peers) {
                BigInteger id = Distance.value(p.id());
                min = min.min(id);
                max = max.max(id);
            }
        }
        int n = sectionLookups.length;
        BigInteger span = max.subtract(min);
        BigInteger[][] out = new BigInteger[n][2];
        for (int i = 0; i < n; i++) {
            out[i][0] = min.add(span.multiply(BigInteger.valueOf(i)).divide(BigInteger.valueOf(n)));
            out[i][1] = min.add(span.multiply(BigInteger.valueOf(i + 1)).divide(BigInteger.valueOf(n)));
        }
        return out;
    }

    long sectionLookup(int i) {
        return sectionLookups[i];
    }

    void setLookup(BigInteger key, long time) {
        BigInteger[][] s = sections();
        for (int i = 0; i < s.length; i++) {
            if (s[i][0].compareTo(key) <= 0 && key.compareTo(s[i][1]) < 0) {
                sectionLookups[i] = time;
                return;
            }
        }
    }
}
