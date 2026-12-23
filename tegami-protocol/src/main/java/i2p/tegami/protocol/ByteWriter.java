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

import java.io.ByteArrayOutputStream;

import i2p.tegami.crypto.Bytes;

/** Writes big-endian fields. Range errors are programming errors and throw unchecked exceptions. */
public final class ByteWriter {
    private final ByteArrayOutputStream out;

    public ByteWriter() {
        this(256);
    }

    public ByteWriter(int initialCapacity) {
        out = new ByteArrayOutputStream(initialCapacity);
    }

    public ByteWriter u8(int v) {
        Bytes.append(out, Bytes.u8(v));
        return this;
    }

    public ByteWriter u16(int v) {
        Bytes.append(out, Bytes.u16(v));
        return this;
    }

    public ByteWriter u32(long v) {
        Bytes.append(out, Bytes.u32(v));
        return this;
    }

    public ByteWriter u64(long v) {
        if (v < 0) {
            throw new IllegalArgumentException("u64 field must not be negative");
        }
        Bytes.append(out, Bytes.u64(v));
        return this;
    }

    public ByteWriter bytes(byte[] b) {
        Bytes.append(out, b);
        return this;
    }

    public ByteWriter bytes32(Bytes32 b) {
        Bytes.append(out, b.bytes());
        return this;
    }

    /** A {@code u16} length followed by the bytes. */
    public ByteWriter var16(byte[] b) {
        return u16(b.length).bytes(b);
    }

    /** A {@code u32} length followed by the bytes. */
    public ByteWriter var32(byte[] b) {
        return u32(b.length).bytes(b);
    }

    /** {@code n} zero bytes. */
    public ByteWriter zeros(int n) {
        Bytes.append(out, new byte[n]);
        return this;
    }

    public int size() {
        return out.size();
    }

    public byte[] toByteArray() {
        return out.toByteArray();
    }
}
