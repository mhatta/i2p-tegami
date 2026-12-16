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

import org.bouncycastle.crypto.digests.SHA256Digest;

/**
 * SHA-256 and the labelled hash {@code H(label, x) = SHA-256(label ‖ x)} (spec section 0).
 */
public final class Hashes {
    public static final int SHA256_SIZE = 32;

    private Hashes() {
    }

    /** SHA-256 of the concatenation of {@code parts}. */
    public static byte[] sha256(byte[]... parts) {
        SHA256Digest d = new SHA256Digest();
        for (byte[] p : parts) {
            d.update(p, 0, p.length);
        }
        byte[] out = new byte[SHA256_SIZE];
        d.doFinal(out, 0);
        return out;
    }

    /**
     * {@code H(label, x)}, where {@code x} is the concatenation of {@code parts}.
     *
     * @param label an ASCII label from {@link Labels}
     */
    public static byte[] h(String label, byte[]... parts) {
        SHA256Digest d = new SHA256Digest();
        byte[] l = Bytes.ascii(label);
        d.update(l, 0, l.length);
        for (byte[] p : parts) {
            d.update(p, 0, p.length);
        }
        byte[] out = new byte[SHA256_SIZE];
        d.doFinal(out, 0);
        return out;
    }
}
