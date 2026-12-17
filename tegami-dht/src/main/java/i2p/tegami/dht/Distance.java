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
import java.util.Comparator;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;

/** XOR distance in the 256-bit key space (spec 6.3). */
public final class Distance {
    /** One past the largest key, 2^256. */
    public static final BigInteger KEY_SPACE = BigInteger.ONE.shiftLeft(256);

    private Distance() {
    }

    /** Compares the distances of {@code a} and {@code b} to {@code key}. */
    public static int compare(Bytes32 key, Bytes32 a, Bytes32 b) {
        byte[] k = key.bytes();
        byte[] x = a.bytes();
        byte[] y = b.bytes();
        for (int i = 0; i < Bytes32.SIZE; i++) {
            int dx = (x[i] ^ k[i]) & 0xFF;
            int dy = (y[i] ^ k[i]) & 0xFF;
            if (dx != dy) {
                return Integer.compare(dx, dy);
            }
        }
        return 0;
    }

    /** Orders destinations by the distance of their node IDs to {@code key}, closest first. */
    public static Comparator<I2PDestination> byDistanceTo(Bytes32 key) {
        return (a, b) -> {
            int c = compare(key, a.nodeId(), b.nodeId());
            // distinct destinations have distinct IDs unless SHA-256 collides
            return c != 0 ? c : a.toHex().compareTo(b.toHex());
        };
    }

    /** The key as an unsigned integer. */
    public static BigInteger value(Bytes32 key) {
        return new BigInteger(1, key.bytes());
    }

    /** The 32-byte key for an unsigned integer below 2^256. */
    public static Bytes32 key(BigInteger value) {
        if (value.signum() < 0 || value.compareTo(KEY_SPACE) >= 0) {
            throw new IllegalArgumentException("outside the key space");
        }
        byte[] raw = value.toByteArray();
        byte[] out = new byte[Bytes32.SIZE];
        int n = Math.min(raw.length, Bytes32.SIZE);
        System.arraycopy(raw, raw.length - n, out, Bytes32.SIZE - n, n);
        return Bytes32.of(out);
    }
}
