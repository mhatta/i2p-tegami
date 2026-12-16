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

/**
 * SymSeal / SymOpen: one layer of symmetric encryption with a one-time key
 * {@code K}, used on return paths (spec sections 5.5, 9.3).
 *
 * <pre>
 * SymSeal(K, label, aad, pt):
 *     key = HKDF-SHA256(ikm = K, salt = empty, info = label, L = 32)
 *     return ChaCha20-Poly1305.Encrypt(key, nonce = 0x00 × 12, aad, pt)
 * </pre>
 *
 * {@code K} MUST be used only once.
 */
public final class SymSeal {
    public static final int KEY_SIZE = 32;
    public static final int OVERHEAD = Aead.TAG_SIZE;

    private static final byte[] NO_SALT = new byte[0];

    private SymSeal() {
    }

    public static byte[] seal(byte[] k, String label, byte[] aad, byte[] plaintext) {
        byte[] key = deriveKey(k, label);
        try {
            return Aead.encrypt(key, aad, plaintext);
        } finally {
            Bytes.zeroize(key);
        }
    }

    public static byte[] open(byte[] k, String label, byte[] aad, byte[] ciphertext) throws DecryptionException {
        byte[] key = deriveKey(k, label);
        try {
            return Aead.decrypt(key, aad, ciphertext);
        } finally {
            Bytes.zeroize(key);
        }
    }

    static byte[] deriveKey(byte[] k, String label) {
        if (k.length != KEY_SIZE) {
            throw new IllegalArgumentException("K must be 32 bytes");
        }
        return Hkdf.key(k, NO_SALT, label);
    }
}
