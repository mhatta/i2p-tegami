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

import java.time.Duration;

import i2p.tegami.protocol.Protocol;

/**
 * DHT parameters. {@link #DEFAULT} follows spec 6.3, 7.7 and 9.2; the
 * values marked pending in the spec are proposals, to be measured in M5.
 *
 * @param k bucket size and number of replicas (spec: 20)
 * @param alpha parallel requests in a lookup (spec: 10)
 * @param siblings size of the S/Kademlia sibling list (spec: 100)
 * @param lookupTimeout upper bound of one lookup (spec: 5 minutes)
 * @param bucketRefresh refresh a bucket that has seen no lookup for this long (spec: 1 hour)
 * @param replicateInterval replication period (spec: 1 hour)
 * @param replicateJitter random spread of the replication period, both ways
 * @param replicatePause pause between items during replication, to stay
 *        under the receivers' rate limits
 * @param maxFailures failures in a row before a peer is removed (pending: 3)
 * @param storeMinAck acknowledgements for a successful store, capped by the
 *        number of nodes found (pending: 3)
 * @param powFloor least proof of work for an Email packet and for an Index entry (network-wide)
 * @param maxIndexEntries entries kept per mailbox (pending)
 * @param maxEmails Email packets kept by this node
 * @param maxBundles key bundles kept by this node
 * @param maxDeletions deletion records kept by this node
 * @param retention how long items and deletion records are kept (spec: 100 days)
 * @param maxLookupQueries upper bound of requests sent by one lookup
 * @param findTimeout how long a lookup waits for an answer to {@code F}
 *        before it asks the next node instead; a later answer is still used
 *        while the lookup runs (M5 measurement: 10 seconds)
 */
public record DhtConfig(int k, int alpha, int siblings, Duration lookupTimeout, Duration bucketRefresh,
        Duration replicateInterval, Duration replicateJitter, Duration replicatePause, int maxFailures,
        int storeMinAck, int powFloor, int maxIndexEntries, int maxEmails, int maxBundles, int maxDeletions,
        Duration retention, int maxLookupQueries, Duration findTimeout) {

    public static final DhtConfig DEFAULT = new DhtConfig(Protocol.K, 10, 100, Duration.ofMinutes(5),
            Duration.ofHours(1), Duration.ofHours(1), Duration.ofMinutes(5), Duration.ofSeconds(1), 3, 3, Protocol.POW_FLOOR,
            10_000, 100_000, 100_000, 1_000_000, Protocol.RETENTION, 500,
            Duration.ofSeconds(10));

    public DhtConfig {
        if (k < 1 || k > Protocol.K || alpha < 1 || siblings < k || maxFailures < 1 || storeMinAck < 1
                || powFloor < 0 || maxIndexEntries < 1 || maxIndexEntries > 0xFFFF || maxEmails < 0
                || maxBundles < 0 || maxDeletions < 0 || maxLookupQueries < 1) {
            throw new IllegalArgumentException("bad DHT parameters");
        }
        if (findTimeout.isNegative() || findTimeout.isZero() || findTimeout.compareTo(lookupTimeout) > 0) {
            throw new IllegalArgumentException("findTimeout must be positive and within the lookup timeout");
        }
        if (replicateJitter.compareTo(replicateInterval) >= 0) {
            throw new IllegalArgumentException("jitter must be shorter than the interval");
        }
    }

    /** The least work for a key bundle: {@code BUNDLE_POW}, or none if none is asked for the rest either. */
    public int bundlePow() {
        return powFloor == 0 ? 0 : Protocol.BUNDLE_POW;
    }

    /**
     * Index entries kept for all mailboxes together. Each Email packet is
     * named by one entry, so twice {@link #maxEmails} leaves room for
     * entries whose packet went elsewhere, while a crowd of made-up
     * mailboxes cannot fill the disk.
     */
    public long maxIndexTotal() {
        return 2L * Math.max(1, maxEmails);
    }

    /** The most certificates for replaced signing keys, of 18 KB each: few identities ever have one. */
    public int maxSuccessions() {
        return maxBundles == 0 ? 0 : Math.max(1, maxBundles / 20);
    }

    public DhtConfig withReplicateInterval(Duration interval, Duration jitter) {
        return new DhtConfig(k, alpha, siblings, lookupTimeout, bucketRefresh, interval, jitter, replicatePause,
                maxFailures, storeMinAck, powFloor, maxIndexEntries, maxEmails, maxBundles, maxDeletions, retention,
                maxLookupQueries, findTimeout);
    }

    public DhtConfig withLimits(int maxIndexEntries, int maxEmails, int maxBundles, int maxDeletions) {
        return new DhtConfig(k, alpha, siblings, lookupTimeout, bucketRefresh, replicateInterval, replicateJitter,
                replicatePause, maxFailures, storeMinAck, powFloor, maxIndexEntries, maxEmails, maxBundles,
                maxDeletions, retention, maxLookupQueries, findTimeout);
    }

    public DhtConfig withPowFloor(int floor) {
        return new DhtConfig(k, alpha, siblings, lookupTimeout, bucketRefresh, replicateInterval, replicateJitter,
                replicatePause, maxFailures, storeMinAck, floor, maxIndexEntries, maxEmails, maxBundles, maxDeletions,
                retention, maxLookupQueries, findTimeout);
    }

    /** For measurements: another {@link #findTimeout}. */
    public DhtConfig withFindTimeout(Duration timeout) {
        return new DhtConfig(k, alpha, siblings, lookupTimeout, bucketRefresh, replicateInterval, replicateJitter,
                replicatePause, maxFailures, storeMinAck, powFloor, maxIndexEntries, maxEmails, maxBundles,
                maxDeletions, retention, maxLookupQueries, timeout);
    }
}
