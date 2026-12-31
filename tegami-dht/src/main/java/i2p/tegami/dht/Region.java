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

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Random;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;

/**
 * How large the part of the key space around a key is that holds {@code k}
 * nodes on average (spec 6.8), and whether a key has more nodes near it than
 * chance would put there. Someone who wants what is stored at a key to disappear
 * places {@code k} nodes nearer to it than all others, which costs little. To
 * fill the whole region, so that hardly one of those picked from it at random
 * is honest, takes hundreds.
 *
 * <p>The size of the network comes from lookups of random keys, which nobody
 * can prepare for: the lower quartile of the last {@value #SAMPLES}. More nodes can only
 * make a place look denser, and whoever fills a region as large as a sixth of the key space
 * does so for a quarter of all keys. The median then was too high once in some thirty times,
 * and a region that is taken for smaller than it is holds only the attacker's nodes. If the
 * estimate is too low, a few more nodes are asked than needed.
 */
final class Region {
    static final int SAMPLES = 16;
    /** Fewer say too little. */
    static final int ENOUGH = 4;
    /** A key is crowded if its {@code k} closest nodes are all within this part of its region: by chance once in some 40 times, as the estimate is low. */
    private static final int CROWDED = 2;
    /** The most nodes of a crowded region that are used besides the closest, as multiples of {@code k}. */
    static final int MOST = 4;
    /** Lookups of random keys in a crowded region, one in each quarter of it. */
    static final int LOOKUPS = 4;

    private final int k;
    private final Deque<Double> samples = new ArrayDeque<>();

    Region(int k) {
        this.k = k;
    }

    private static BigInteger distance(Bytes32 key, I2PDestination d) {
        return Distance.value(key).xor(Distance.value(d.nodeId()));
    }

    /** Takes note of what a lookup of a random key found, closest first. */
    synchronized void sample(Bytes32 random, List<I2PDestination> closest) {
        if (closest.isEmpty()) {
            return;
        }
        double n = closest.size();
        if (n >= k) {
            double part = distance(random, closest.get(k - 1)).doubleValue() / Distance.KEY_SPACE.doubleValue();
            n = part == 0 ? n : (k - 1) / part;
        }
        samples.addLast(n);
        if (samples.size() > SAMPLES) {
            samples.removeFirst();
        }
    }

    synchronized boolean settled() {
        return samples.size() >= SAMPLES;
    }

    /** About how many nodes there are, or 0 as long as too little is known. */
    synchronized double networkSize() {
        if (samples.size() < ENOUGH) {
            return 0;
        }
        List<Double> s = new ArrayList<>(samples);
        Collections.sort(s);
        return s.get(s.size() / 4);
    }

    /** The distance within which {@code k} nodes are expected; {@code null} if that is not known, or everywhere. */
    BigInteger radius() {
        double n = networkSize();
        return n <= k ? null
                : new java.math.BigDecimal(Distance.KEY_SPACE).multiply(java.math.BigDecimal.valueOf(k / n)).toBigInteger();
    }

    /**
     * The {@link #radius} if the {@code k} closest nodes, in this order, are
     * nearer to {@code key} than chance would have them; else {@code null}.
     */
    BigInteger crowded(Bytes32 key, List<I2PDestination> closest) {
        BigInteger r = radius();
        return r != null && closest.size() >= k
                && distance(key, closest.get(k - 1)).multiply(BigInteger.valueOf(CROWDED)).compareTo(r) < 0 ? r : null;
    }

    /** A random key in each quarter of the region of {@code key}. */
    static List<Bytes32> targets(Bytes32 key, BigInteger radius, Random random) {
        BigInteger quarter = radius.shiftRight(2).max(BigInteger.ONE);
        List<Bytes32> out = new ArrayList<>();
        for (int i = 0; i < LOOKUPS; i++) {
            BigInteger d = quarter.multiply(BigInteger.valueOf(i)).add(new BigInteger(256, random).mod(quarter));
            out.add(Distance.key(Distance.value(key).xor(d)));
        }
        return out;
    }

    /**
     * Nodes of the region besides {@code closest}, at most {@code most}: any of
     * them, since those nearer are more likely to be the attacker's.
     */
    static List<I2PDestination> others(Bytes32 key, BigInteger radius, Collection<I2PDestination> known,
            Collection<I2PDestination> closest, int most, Random random) {
        List<I2PDestination> out = new ArrayList<>();
        for (I2PDestination d : new java.util.LinkedHashSet<>(known)) {
            if (!closest.contains(d) && distance(key, d).compareTo(radius) < 0) {
                out.add(d);
            }
        }
        Collections.shuffle(out, random);
        return out.size() > most ? new ArrayList<>(out.subList(0, most)) : out;
    }
}
