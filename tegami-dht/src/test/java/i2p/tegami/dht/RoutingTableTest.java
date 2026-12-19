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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;

class RoutingTableTest {
    final Random rnd = new Random(1);
    final long now = TestPackets.T0;
    final I2PDestination local = TestPackets.destination(rnd);
    final RoutingTable t = new RoutingTable(local, DhtConfig.DEFAULT, now);

    List<I2PDestination> fill(int n) {
        List<I2PDestination> all = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            I2PDestination d = TestPackets.destination(rnd);
            all.add(d);
            t.seen(d, now);
        }
        return all;
    }

    @Test
    void siblingsAreTheClosestPeers() {
        List<I2PDestination> all = fill(1000);
        all.sort(Distance.byDistanceTo(local.nodeId()));
        List<I2PDestination> sib = new ArrayList<>();
        for (Peer p : t.siblingPeers()) {
            sib.add(p.destination());
        }
        assertEquals(all.subList(0, 100), sib);
    }

    @Test
    void farBucketsStayBounded() {
        fill(5000);
        // only the buckets on the path to the local ID split: about log2(n / k) of them
        assertTrue(t.bucketCount() < 20, "buckets: " + t.bucketCount());
        assertTrue(t.size() <= 100 + 20 * t.bucketCount());
        assertTrue(t.size() >= 100 + 20, "size: " + t.size());
    }

    @Test
    void closestIsSortedAndComplete() {
        fill(300);
        Bytes32 key = Bytes32.random(TestPackets.R);
        List<I2PDestination> all = new ArrayList<>();
        for (Peer p : t.peers()) {
            all.add(p.destination());
        }
        all.sort(Distance.byDistanceTo(key));
        assertEquals(all.subList(0, 20), t.closest(key, 20, now));
    }

    @Test
    void localNodeIsNeverAdded() {
        t.seen(local, now);
        assertEquals(0, t.size());
    }

    @Test
    void failuresLockThenRemove() {
        List<I2PDestination> ds = fill(30);
        I2PDestination d = ds.get(0);
        assertFalse(t.noResponse(d, now));
        assertFalse(t.closest(d.nodeId(), 50, now).contains(d), "locked for 2 minutes");
        assertTrue(t.closest(d.nodeId(), 50, now + 121_000).contains(d));
        t.responded(d, now);
        assertEquals(0, t.peers().stream().filter(p -> p.destination().equals(d)).findFirst().get().failures());
        assertFalse(t.noResponse(d, now));
        assertFalse(t.noResponse(d, now));
        assertTrue(t.size() > 20);
        assertTrue(t.noResponse(d, now), "three in a row, with more than k peers left");
        assertFalse(t.contains(d));
    }

    /** On a small network a failing peer is kept, locked, and still used if it is all there is. */
    @Test
    void smallTablesKeepFailingPeers() {
        I2PDestination d = fill(1).get(0);
        for (int i = 0; i < 5; i++) {
            assertFalse(t.noResponse(d, now));
        }
        assertTrue(t.contains(d));
        assertEquals(List.of(d), t.closest(d.nodeId(), 5, now), "locked, but better than nobody");
        assertTrue(t.noResponse(d, now + RoutingTable.STALE_MS + 1), "not heard from for a day");
        assertFalse(t.contains(d));
    }

    @Test
    void removedSiblingIsReplacedFromTheBuckets() {
        fill(400);
        List<Peer> before = t.siblingPeers();
        I2PDestination gone = before.get(0).destination();
        int size = t.size();
        t.remove(gone);
        assertEquals(100, t.siblingPeers().size());
        assertFalse(t.contains(gone));
        // the bucket that gave a peer to the sibling list refills from its cache
        assertTrue(t.size() == size || t.size() == size - 1);
    }

    @Test
    void replacementCacheFillsABucket() {
        fill(3000);
        // pick a full far bucket peer, remove it, and the bucket stays full
        Peer far = null;
        HashSet<I2PDestination> sibs = new HashSet<>();
        for (Peer p : t.siblingPeers()) {
            sibs.add(p.destination());
        }
        for (Peer p : t.peers()) {
            if (!sibs.contains(p.destination())) {
                far = p;
                break;
            }
        }
        int size = t.size();
        t.remove(far.destination());
        assertEquals(size, t.size(), "a replacement took its place");
    }

    @Test
    void refreshTargetsFollowLookups() {
        fill(500);
        assertTrue(t.refreshTargets(now, Duration.ofHours(1), rnd).isEmpty());
        long later = now + 3_600_000;
        List<Bytes32> targets = t.refreshTargets(later, Duration.ofHours(1), rnd);
        assertEquals(t.bucketCount() + 5, targets.size(), "every bucket and the five sibling sections");
        for (Bytes32 k : targets) {
            t.lookupDone(k, later);
        }
        assertTrue(t.refreshTargets(later, Duration.ofHours(1), rnd).isEmpty());
    }

    @Test
    void reachablePrefersRecentAndHealthy() {
        List<I2PDestination> ds = fill(3);
        t.seen(ds.get(1), now + 10);
        t.noResponse(ds.get(2), now);
        assertEquals(List.of(ds.get(1), ds.get(0)), t.reachable(5, now + 20));
    }
}
