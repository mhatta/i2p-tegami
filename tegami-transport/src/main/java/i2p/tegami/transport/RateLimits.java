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

/**
 * Per-sender request limits (spec 6.5). The defaults are pending in the spec and
 * will be measured in M5.
 *
 * @param burst             requests a sender may make at once
 * @param perSecond         sustained requests per second per sender
 * @param maxTrackedSenders senders remembered at once; the least recently seen
 *                          are forgotten first, so memory stays bounded
 */
public record RateLimits(int burst, double perSecond, int maxTrackedSenders) {
    /** Proposed defaults: bursts of 60, then 2 per second. */
    public static final RateLimits DEFAULT = new RateLimits(60, 2.0, 10_000);

    /** No limit, for tests. */
    public static final RateLimits UNLIMITED = new RateLimits(Integer.MAX_VALUE, Double.MAX_VALUE, 1);

    public RateLimits {
        if (burst < 1 || perSecond <= 0 || maxTrackedSenders < 1) {
            throw new IllegalArgumentException("limits must be positive");
        }
    }
}
