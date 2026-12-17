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

package i2p.tegami.transport.sim;

/**
 * How the simulated network behaves.
 *
 * @param minLatencyMillis shortest one-way delay
 * @param maxLatencyMillis longest one-way delay; delays are uniform in between, so
 *                         datagrams can overtake each other
 * @param lossRate         probability that a datagram is lost, 0–1
 */
public record NetworkConditions(long minLatencyMillis, long maxLatencyMillis, double lossRate) {

    /** Roughly what I2P datagrams see: 0.5–3 s one way, 5 % loss. */
    public static final NetworkConditions I2P_LIKE = new NetworkConditions(500, 3000, 0.05);

    /** No delay and no loss. */
    public static final NetworkConditions PERFECT = new NetworkConditions(0, 0, 0);

    public NetworkConditions {
        if (minLatencyMillis < 0 || maxLatencyMillis < minLatencyMillis) {
            throw new IllegalArgumentException("bad latency range");
        }
        if (lossRate < 0 || lossRate > 1) {
            throw new IllegalArgumentException("lossRate must be 0..1");
        }
    }
}
