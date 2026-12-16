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

package i2p.tegami.protocol;

import java.security.SecureRandom;
import java.util.Arrays;

import i2p.tegami.crypto.Bytes;

/**
 * An immutable 32-byte value: a DHT key, a hash, a correlation ID, a message ID
 * or a deletion authorisation. Equality is by content.
 */
public final class Bytes32 {
    public static final int SIZE = 32;
    public static final Bytes32 ZERO = new Bytes32(new byte[SIZE]);

    private final byte[] value;

    private Bytes32(byte[] value) {
        this.value = value;
    }

    /** Copies a 32-byte array. */
    public static Bytes32 of(byte[] value) {
        if (value.length != SIZE) {
            throw new IllegalArgumentException("expected 32 bytes, got " + value.length);
        }
        return new Bytes32(value.clone());
    }

    public static Bytes32 fromHex(String hex) {
        return of(Bytes.fromHex(hex));
    }

    public static Bytes32 random(SecureRandom random) {
        byte[] b = new byte[SIZE];
        random.nextBytes(b);
        return new Bytes32(b);
    }

    /** A copy of the bytes. */
    public byte[] bytes() {
        return value.clone();
    }

    /** Writes the bytes into {@code dst} at {@code off}. */
    public void copyTo(byte[] dst, int off) {
        System.arraycopy(value, 0, dst, off, SIZE);
    }

    /** Content comparison in constant time, for secrets (e.g. comparing {@code DV}). */
    public boolean constantTimeEquals(Bytes32 other) {
        return Bytes.constantTimeEquals(value, other.value);
    }

    public String toHex() {
        return Bytes.toHex(value);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Bytes32 b && Arrays.equals(value, b.value);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(value);
    }

    @Override
    public String toString() {
        return toHex();
    }
}
