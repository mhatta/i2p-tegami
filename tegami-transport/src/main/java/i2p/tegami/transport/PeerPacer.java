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

import java.util.LinkedHashMap;
import java.util.Map;

import i2p.tegami.protocol.I2PDestination;

/**
 * The other side of {@link RateLimiter}: keeps the requests sent to each peer
 * within that peer's limit, so that they wait here instead of being refused
 * there and timing out. Peers are assumed to use the same limits as this
 * node. To leave room for delays that bunch requests up on the way, it uses
 * half the burst and 90 % of the rate.
 *
 * <p>Like {@link SendPacer} it hands out reservations: each request is told
 * how long to wait, and requests to one peer leave in order.
 */
public final class PeerPacer {
    private final double burst;
    private final double perSecond;
    private final boolean unlimited;
    private final Map<I2PDestination, double[]> buckets; // {tokens, updated}

    public PeerPacer(RateLimits limits) {
        this.unlimited = limits.burst() == Integer.MAX_VALUE;
        this.burst = Math.max(1, limits.burst() / 2);
        this.perSecond = limits.perSecond() * 0.9;
        this.buckets = new LinkedHashMap<>(256, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<I2PDestination, double[]> eldest) {
                return size() > limits.maxTrackedSenders();
            }
        };
    }

    /**
     * Reserves one request to {@code peer} at {@code now}.
     *
     * @return how many milliseconds to wait before sending it
     */
    public synchronized long reserve(I2PDestination peer, long now) {
        if (unlimited) {
            return 0;
        }
        double[] b = buckets.get(peer);
        if (b == null) {
            b = new double[] {burst, now};
            buckets.put(peer, b);
        } else if (now > b[1]) {
            b[0] = Math.min(burst, b[0] + (now - b[1]) / 1000.0 * perSecond);
            b[1] = now;
        }
        b[0] -= 1;
        return b[0] >= 0 ? 0 : (long) Math.ceil(-b[0] * 1000.0 / perSecond);
    }
}
