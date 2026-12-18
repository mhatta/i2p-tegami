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
 * Keeps outgoing datagrams under a byte rate, so a burst of stores does not
 * overrun the router's bandwidth limit (i2pd's default is 32 KB/s, and a
 * router drops what does not fit; m5.md, {@code mixed} run).
 *
 * <p>A token bucket that may go into debt: each send takes its size from the
 * bucket and waits until the bucket is no longer negative. The bucket refills
 * at the rate and holds at most {@code burst} bytes. Reservations are handed
 * out in order, so datagrams leave in the order they were reserved.
 */
public final class SendPacer {
    /** The smallest burst: one datagram of the largest kind fits. */
    public static final int MIN_BURST = 20 * 1024;

    private final long bytesPerSecond;
    private final long burst;
    private double tokens;
    private long last = Long.MIN_VALUE;

    /** @param bytesPerSecond the rate, or 0 for no limit */
    public SendPacer(long bytesPerSecond) {
        if (bytesPerSecond < 0) {
            throw new IllegalArgumentException("negative rate");
        }
        this.bytesPerSecond = bytesPerSecond;
        this.burst = Math.max(bytesPerSecond, MIN_BURST);
        this.tokens = burst;
    }

    /** A pacer that never delays. */
    public static SendPacer unlimited() {
        return new SendPacer(0);
    }

    public long bytesPerSecond() {
        return bytesPerSecond;
    }

    /**
     * Reserves {@code bytes} at time {@code now}.
     *
     * @return how many milliseconds to wait before sending them
     */
    public synchronized long reserve(int bytes, long now) {
        if (bytesPerSecond == 0) {
            return 0;
        }
        if (last != Long.MIN_VALUE && now > last) {
            tokens = Math.min(burst, tokens + (now - last) * bytesPerSecond / 1000.0);
        }
        if (now > last) {
            last = now;
        }
        tokens -= bytes;
        return tokens >= 0 ? 0 : (long) Math.ceil(-tokens * 1000.0 / bytesPerSecond);
    }
}
