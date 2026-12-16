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

import i2p.tegami.crypto.Bytes;

/**
 * Reads big-endian fields from a byte array without ever reading past its end.
 * <p>
 * Every length taken from the input is checked against the bytes actually
 * remaining before anything is allocated (spec section 12, MUST), so a hostile
 * length field cannot make the reader allocate more memory than the packet
 * itself occupies.
 */
public final class ByteReader {
    private final byte[] data;
    private final int end;
    private int pos;

    public ByteReader(byte[] data) {
        this(data, 0, data.length);
    }

    public ByteReader(byte[] data, int off, int len) {
        if (off < 0 || len < 0 || off > data.length - len) {
            throw new IndexOutOfBoundsException();
        }
        this.data = data;
        this.pos = off;
        this.end = off + len;
    }

    public int remaining() {
        return end - pos;
    }

    public int position() {
        return pos;
    }

    private void need(int n, String what) throws MalformedPacketException {
        if (n < 0 || n > end - pos) {
            throw new MalformedPacketException(what + ": need " + n + " bytes, " + (end - pos) + " left");
        }
    }

    public int u8(String what) throws MalformedPacketException {
        need(1, what);
        return data[pos++] & 0xFF;
    }

    public int u16(String what) throws MalformedPacketException {
        need(2, what);
        int v = ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
        pos += 2;
        return v;
    }

    public long u32(String what) throws MalformedPacketException {
        need(4, what);
        long v = Bytes.readU32(data, pos);
        pos += 4;
        return v;
    }

    /** A {@code u64}. Values with the top bit set are rejected: no field needs them. */
    public long u64(String what) throws MalformedPacketException {
        need(8, what);
        long v = 0;
        for (int i = 0; i < 8; i++) {
            v = (v << 8) | (data[pos + i] & 0xFF);
        }
        pos += 8;
        if (v < 0) {
            throw new MalformedPacketException(what + ": value out of range");
        }
        return v;
    }

    /**
     * A {@code u32} length field, checked to be at most {@code max} and at most
     * the bytes remaining.
     */
    public int length32(String what, int max) throws MalformedPacketException {
        long v = u32(what);
        if (v > max || v > remaining()) {
            throw new MalformedPacketException(what + ": length " + v + " too large");
        }
        return (int) v;
    }

    /** A {@code u16} length field, checked like {@link #length32}. */
    public int length16(String what, int max) throws MalformedPacketException {
        int v = u16(what);
        if (v > max || v > remaining()) {
            throw new MalformedPacketException(what + ": length " + v + " too large");
        }
        return v;
    }

    public byte[] bytes(int n, String what) throws MalformedPacketException {
        need(n, what);
        byte[] out = new byte[n];
        System.arraycopy(data, pos, out, 0, n);
        pos += n;
        return out;
    }

    public Bytes32 bytes32(String what) throws MalformedPacketException {
        need(Bytes32.SIZE, what);
        Bytes32 v = Bytes32.of(Bytes.slice(data, pos, Bytes32.SIZE));
        pos += Bytes32.SIZE;
        return v;
    }

    /** Skips {@code n} bytes. */
    public void skip(int n, String what) throws MalformedPacketException {
        need(n, what);
        pos += n;
    }

    /** All remaining bytes. */
    public byte[] rest() {
        byte[] out = Bytes.slice(data, pos, end - pos);
        pos = end;
        return out;
    }

    /** Requires a specific byte value (type and version fields). */
    public void expect(int value, String what) throws MalformedPacketException {
        int v = u8(what);
        if (v != value) {
            throw new MalformedPacketException(what + ": expected 0x" + Integer.toHexString(value) + ", got 0x"
                    + Integer.toHexString(v));
        }
    }

    /** Requires that the whole input has been consumed. */
    public void expectEnd(String what) throws MalformedPacketException {
        if (pos != end) {
            throw new MalformedPacketException(what + ": " + (end - pos) + " trailing bytes");
        }
    }
}
