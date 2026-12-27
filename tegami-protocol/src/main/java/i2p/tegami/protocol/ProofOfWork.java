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

import org.bouncycastle.crypto.digests.SHA256Digest;

import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.Labels;

/**
 * The 10-byte proof of work attached to each Index entry (spec 8.4).
 *
 * <pre>
 * POW = ALG(u8) ‖ DIFF(u8) ‖ NONCE(u64)
 * ALG = 0 : none (all ten bytes zero)
 * ALG = 1 : the first DIFF bits of H("tegami/pow/v1", MBX ‖ KEY ‖ u8(DIFF) ‖ NONCE) are zero
 * ALG = 2 : reserved (memory-hard, pending)
 * </pre>
 *
 * The nonce is bound to both the mailbox and the Email packet key, so a proof
 * cannot be reused for another entry.
 *
 * @param alg   {@code ALG}
 * @param diff  {@code DIFF}, 0–255
 * @param nonce {@code NONCE}, an unsigned 64-bit value held in a {@code long}
 */
public record ProofOfWork(int alg, int diff, long nonce) {
    public static final int SIZE = 10;
    public static final int ALG_NONE = 0;
    public static final int ALG_HASHCASH = 1;
    public static final int ALG_RESERVED_ARGON2 = 2;
    public static final ProofOfWork NONE = new ProofOfWork(ALG_NONE, 0, 0);

    public ProofOfWork {
        if (alg < 0 || alg > 0xFF || diff < 0 || diff > 0xFF) {
            throw new IllegalArgumentException("ALG and DIFF are u8");
        }
    }

    /**
     * Finds the smallest nonce, counting from {@code start}, that gives
     * {@code diff} leading zero bits. Expected work: 2<sup>diff</sup> hashes.
     */
    public static ProofOfWork compute(Bytes32 mbx, Bytes32 key, int diff, long start) {
        return find(Bytes.concat(Bytes.ascii(Labels.POW), mbx.bytes(), key.bytes(), Bytes.u8(diff)), diff, start);
    }

    /** As {@link #compute(Bytes32, Bytes32, int)}, for the Email packet {@code key} itself (spec 5.1). */
    public static ProofOfWork computeEmail(Bytes32 key, int diff) {
        return find(Bytes.concat(Bytes.ascii(Labels.EMAIL_POW), key.bytes(), Bytes.u8(diff)), diff, 0);
    }

    /** As {@link #compute(Bytes32, Bytes32, int)}, for the key bundle at {@code bkey} that is valid from {@code from} (spec 3.2). */
    public static ProofOfWork computeBundle(Bytes32 bkey, long from, int diff) {
        return find(Bytes.concat(Bytes.ascii(Labels.BUNDLE_POW), bkey.bytes(), Bytes.u64(from), Bytes.u8(diff)), diff, 0);
    }

    private static ProofOfWork find(byte[] prefix, int diff, long start) {
        if (diff < 1 || diff > 64) {
            throw new IllegalArgumentException("difficulty must be 1..64");
        }
        SHA256Digest d = new SHA256Digest();
        byte[] h = new byte[32];
        byte[] n = new byte[8];
        for (long nonce = start; ; nonce++) {
            write64(n, nonce);
            d.update(prefix, 0, prefix.length);
            d.update(n, 0, 8);
            d.doFinal(h, 0);
            if (leadingZeros(h, diff)) {
                return new ProofOfWork(ALG_HASHCASH, diff, nonce);
            }
            if (nonce == start - 1) {
                throw new IllegalStateException("nonce space exhausted");
            }
        }
    }

    /** {@link #compute(Bytes32, Bytes32, int, long)} from nonce 0. */
    public static ProofOfWork compute(Bytes32 mbx, Bytes32 key, int diff) {
        return compute(mbx, key, diff, 0);
    }

    /**
     * Whether this proof is well formed and correct for the entry. ALG 0 is
     * valid only as ten zero bytes, with difficulty 0; ALG 2 and unknown
     * algorithms are never valid.
     */
    public boolean verify(Bytes32 mbx, Bytes32 key) {
        return alg == ALG_HASHCASH ? leadingZeros(hash(mbx, key, diff, nonce), diff) : isNone();
    }

    /** As {@link #verify}, for the Email packet {@code key} itself. */
    public boolean verifyEmail(Bytes32 key) {
        return alg == ALG_HASHCASH ? leadingZeros(emailHash(key, diff, nonce), diff) : isNone();
    }

    /** As {@link #verify}, for a key bundle. */
    public boolean verifyBundle(Bytes32 bkey, long from) {
        return alg == ALG_HASHCASH ? leadingZeros(bundleHash(bkey, from, diff, nonce), diff) : isNone();
    }

    private boolean isNone() {
        return alg == ALG_NONE && diff == 0 && nonce == 0;
    }

    /** The difficulty this proof demonstrates if valid: {@code DIFF} for ALG 1, otherwise 0. */
    public int difficulty() {
        return alg == ALG_HASHCASH ? diff : 0;
    }

    /** {@code H("tegami/pow/v1", MBX ‖ KEY ‖ u8(DIFF) ‖ NONCE)}. */
    public static byte[] hash(Bytes32 mbx, Bytes32 key, int diff, long nonce) {
        byte[] n = new byte[8];
        write64(n, nonce);
        return i2p.tegami.crypto.Hashes.h(Labels.POW, mbx.bytes(), key.bytes(), Bytes.u8(diff), n);
    }

    /** {@code H("tegami/email-pow/v1", KEY ‖ u8(DIFF) ‖ NONCE)}. */
    public static byte[] emailHash(Bytes32 key, int diff, long nonce) {
        byte[] n = new byte[8];
        write64(n, nonce);
        return i2p.tegami.crypto.Hashes.h(Labels.EMAIL_POW, key.bytes(), Bytes.u8(diff), n);
    }

    /** {@code H("tegami/bundle-pow/v1", BKEY ‖ FROM ‖ u8(DIFF) ‖ NONCE)}. */
    public static byte[] bundleHash(Bytes32 bkey, long from, int diff, long nonce) {
        byte[] n = new byte[8];
        write64(n, nonce);
        return i2p.tegami.crypto.Hashes.h(Labels.BUNDLE_POW, bkey.bytes(), Bytes.u64(from), Bytes.u8(diff), n);
    }

    public byte[] encode() {
        byte[] n = new byte[8];
        write64(n, nonce);
        return Bytes.concat(Bytes.u8(alg), Bytes.u8(diff), n);
    }

    public static ProofOfWork read(ByteReader r) throws MalformedPacketException {
        int alg = r.u8("POW ALG");
        int diff = r.u8("POW DIFF");
        byte[] n = r.bytes(8, "POW NONCE");
        long nonce = 0;
        for (byte b : n) {
            nonce = (nonce << 8) | (b & 0xFF);
        }
        return new ProofOfWork(alg, diff, nonce);
    }

    private static void write64(byte[] out, long v) {
        for (int i = 7; i >= 0; i--) {
            out[i] = (byte) v;
            v >>>= 8;
        }
    }

    private static boolean leadingZeros(byte[] h, int bits) {
        int full = bits / 8;
        for (int i = 0; i < full; i++) {
            if (h[i] != 0) {
                return false;
            }
        }
        int rem = bits % 8;
        return rem == 0 || (h[full] & (0xFF << (8 - rem)) & 0xFF) == 0;
    }
}
