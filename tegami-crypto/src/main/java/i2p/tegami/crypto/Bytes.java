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

package i2p.tegami.crypto;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import org.bouncycastle.util.Arrays;
import org.bouncycastle.util.encoders.DecoderException;
import org.bouncycastle.util.encoders.Hex;

/**
 * Byte array helpers used across the protocol.
 * <p>
 * All integers are big-endian (spec section 0). {@link #zeroize(byte[])} and
 * {@link #concat(byte[]...)} replace I2P-Bote's {@code Util.zeroOut} and
 * {@code Util.concat}.
 */
public final class Bytes {
    private Bytes() {
    }

    /** Concatenates the given arrays ({@code a ‖ b ‖ ...}). {@code null} is not allowed. */
    public static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) {
            length = Math.addExact(length, part.length);
        }
        byte[] out = new byte[length];
        int off = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, off, part.length);
            off += part.length;
        }
        return out;
    }

    /** Returns {@code len} bytes of {@code src} starting at {@code off}. */
    public static byte[] slice(byte[] src, int off, int len) {
        if (off < 0 || len < 0 || off > src.length - len) {
            throw new IndexOutOfBoundsException("slice " + off + "+" + len + " of " + src.length);
        }
        byte[] out = new byte[len];
        System.arraycopy(src, off, out, 0, len);
        return out;
    }

    /** Overwrites the array with zeros. Accepts {@code null}. */
    public static void zeroize(byte[] array) {
        if (array != null) {
            java.util.Arrays.fill(array, (byte) 0);
        }
    }

    /** Overwrites the array with zeros. Accepts {@code null}. */
    public static void zeroize(char[] array) {
        if (array != null) {
            java.util.Arrays.fill(array, '\0');
        }
    }

    /** Compares two arrays in time that depends only on their lengths. */
    public static boolean constantTimeEquals(byte[] a, byte[] b) {
        return Arrays.constantTimeAreEqual(a, b);
    }

    /** {@code u8}: one unsigned byte. */
    public static byte[] u8(int value) {
        if (value < 0 || value > 0xFF) {
            throw new IllegalArgumentException("u8 out of range: " + value);
        }
        return new byte[] {(byte) value};
    }

    /** {@code u16}: two bytes, big-endian. */
    public static byte[] u16(int value) {
        if (value < 0 || value > 0xFFFF) {
            throw new IllegalArgumentException("u16 out of range: " + value);
        }
        return new byte[] {(byte) (value >>> 8), (byte) value};
    }

    /** {@code u32}: four bytes, big-endian. The argument is treated as unsigned. */
    public static byte[] u32(long value) {
        if (value < 0 || value > 0xFFFF_FFFFL) {
            throw new IllegalArgumentException("u32 out of range: " + value);
        }
        return new byte[] {(byte) (value >>> 24), (byte) (value >>> 16), (byte) (value >>> 8), (byte) value};
    }

    /** {@code u64}: eight bytes, big-endian. */
    public static byte[] u64(long value) {
        byte[] out = new byte[8];
        for (int i = 7; i >= 0; i--) {
            out[i] = (byte) value;
            value >>>= 8;
        }
        return out;
    }

    /** Reads a big-endian {@code u32} as a non-negative {@code long}. */
    public static long readU32(byte[] src, int off) {
        return ((src[off] & 0xFFL) << 24) | ((src[off + 1] & 0xFFL) << 16)
                | ((src[off + 2] & 0xFFL) << 8) | (src[off + 3] & 0xFFL);
    }

    /** ASCII bytes of a string; rejects non-ASCII characters. */
    public static byte[] ascii(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) > 0x7F) {
                throw new IllegalArgumentException("not ASCII: " + s);
            }
        }
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    /** UTF-8 bytes of a string. */
    public static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** Lower-case hexadecimal. */
    public static String toHex(byte[] data) {
        return Hex.toHexString(data);
    }

    /**
     * Parses hexadecimal (either case).
     *
     * @throws IllegalArgumentException if it is not
     */
    public static byte[] fromHex(String hex) {
        try {
            return Hex.decodeStrict(hex);
        } catch (DecoderException e) {
            throw new IllegalArgumentException("not hexadecimal", e);
        }
    }

    /** Appends all of {@code b}; as {@code writeBytes}, which Android 8.0 lacks. */
    public static void append(ByteArrayOutputStream out, byte[] b) {
        out.write(b, 0, b.length);
    }
}
