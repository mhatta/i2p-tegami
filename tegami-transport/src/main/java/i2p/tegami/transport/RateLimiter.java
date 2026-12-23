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

package i2p.tegami.transport;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

import i2p.tegami.protocol.I2PDestination;

/**
 * Token buckets per sender (spec 6.5, MUST). A sender that runs out of tokens
 * gets status 9; to avoid answering a flood with a flood, it is told so at most
 * once per second.
 */
public final class RateLimiter {

    /** What to do with a request. */
    public enum Decision {
        /** Handle it. */
        ALLOW,
        /** Refuse it and answer with status 9. */
        REFUSE_AND_NOTIFY,
        /** Refuse it silently: the sender was told recently. */
        REFUSE
    }

    private static final long NOTIFY_INTERVAL_MILLIS = 1000;

    private final RateLimits limits;
    private final Map<I2PDestination, Bucket> buckets;
    private final Bucket overflow = new Bucket();

    private static final class Bucket {
        double tokens;
        long updated;
        long lastNotified = Long.MIN_VALUE;
    }

    public RateLimiter(RateLimits limits) {
        this.limits = limits;
        overflow.tokens = limits.burst();
        this.buckets = new LinkedHashMap<>(256, 0.75f, true);
    }

    /**
     * Senders who have not been seen for a while are forgotten only once their
     * bucket would be full again: forgetting one earlier would hand it a full
     * bucket, and a crowd of destinations could cycle through the table to
     * escape the limit. While the table is full of active senders, newcomers
     * share one bucket.
     */
    private Bucket bucketFor(I2PDestination sender, long now) {
        Bucket b = buckets.get(sender);
        if (b != null) {
            return b;
        }
        if (buckets.size() >= limits.maxTrackedSenders()) {
            Iterator<Map.Entry<I2PDestination, Bucket>> it = buckets.entrySet().iterator();
            Bucket eldest = it.hasNext() ? it.next().getValue() : null;
            if (eldest == null || !rested(eldest, now)) {
                return overflow;
            }
            it.remove();
        }
        b = new Bucket();
        b.tokens = limits.burst();
        b.updated = now;
        buckets.put(sender, b);
        return b;
    }

    private boolean rested(Bucket b, long now) {
        return b.tokens + Math.max(0, now - b.updated) / 1000.0 * limits.perSecond() >= limits.burst();
    }

    public synchronized Decision check(I2PDestination sender, long now) {
        if (limits.burst() == Integer.MAX_VALUE) {
            return Decision.ALLOW;
        }
        Bucket b = bucketFor(sender, now);
        if (now > b.updated) {
            b.tokens = Math.min(limits.burst(), b.tokens + (now - b.updated) / 1000.0 * limits.perSecond());
            b.updated = now;
        }
        if (b.tokens >= 1) {
            b.tokens -= 1;
            return Decision.ALLOW;
        }
        if (b.lastNotified == Long.MIN_VALUE || now - b.lastNotified >= NOTIFY_INTERVAL_MILLIS) {
            b.lastNotified = now;
            return Decision.REFUSE_AND_NOTIFY;
        }
        return Decision.REFUSE;
    }

    /** Senders currently tracked. */
    public synchronized int trackedSenders() {
        return buckets.size();
    }
}
