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

import java.security.SecureRandom;

/**
 * Seal / Open: one-shot public-key encryption to an X-Wing key (spec section 5.4).
 *
 * <pre>
 * Seal(KEMPK, label, aad, pt):
 *     (ss, ct) = XWing.Encapsulate(KEMPK)
 *     key = HKDF-SHA256(ikm = ss, salt = SHA-256(ct), info = label, L = 32)
 *     c   = ChaCha20-Poly1305.Encrypt(key, nonce = 0x00 × 12, aad, pt)
 *     return ct ‖ c                    // length = 1,120 + len(pt) + 16
 * </pre>
 *
 * The AEAD key is fresh for every encapsulation, so a fixed nonce is safe.
 */
public final class Seal {
    /** Bytes that sealing adds to the plaintext: the KEM ciphertext and the AEAD tag. */
    public static final int OVERHEAD = XWing.CIPHERTEXT_SIZE + Aead.TAG_SIZE; // 1,136

    private Seal() {
    }

    /** Seals {@code plaintext} to {@code kemPublicKey}. */
    public static byte[] seal(byte[] kemPublicKey, String label, byte[] aad, byte[] plaintext, SecureRandom random) {
        return finish(XWing.encapsulate(kemPublicKey, random), label, aad, plaintext);
    }

    /** Derandomised {@link #seal}, with a fixed X-Wing {@code eseed}. Only for test vectors. */
    public static byte[] sealDerand(byte[] kemPublicKey, String label, byte[] aad, byte[] plaintext, byte[] eseed) {
        return finish(XWing.encapsulateDerand(kemPublicKey, eseed), label, aad, plaintext);
    }

    /**
     * Opens a sealed message.
     *
     * @param kemSeed the recipient's X-Wing decapsulation key
     * @throws DecryptionException if the message was not sealed to this key with
     *         this label and associated data, or was modified
     */
    public static byte[] open(byte[] kemSeed, String label, byte[] aad, byte[] sealed) throws DecryptionException {
        if (sealed.length < OVERHEAD) {
            throw new DecryptionException("sealed message too short");
        }
        byte[] ct = Bytes.slice(sealed, 0, XWing.CIPHERTEXT_SIZE);
        byte[] c = Bytes.slice(sealed, XWing.CIPHERTEXT_SIZE, sealed.length - XWing.CIPHERTEXT_SIZE);
        byte[] ss = XWing.decapsulate(ct, kemSeed);
        byte[] key = deriveKey(ss, ct, label);
        try {
            return Aead.decrypt(key, aad, c);
        } finally {
            Bytes.zeroize(ss);
            Bytes.zeroize(key);
        }
    }

    /** The AEAD key: {@code HKDF-SHA256(ikm = ss, salt = SHA-256(ct), info = label, L = 32)}. */
    static byte[] deriveKey(byte[] sharedSecret, byte[] kemCiphertext, String label) {
        return Hkdf.key(sharedSecret, Hashes.sha256(kemCiphertext), label);
    }

    private static byte[] finish(XWing.Encapsulation enc, String label, byte[] aad, byte[] plaintext) {
        byte[] ss = enc.sharedSecret();
        byte[] ct = enc.ciphertext();
        byte[] key = deriveKey(ss, ct, label);
        try {
            return Bytes.concat(ct, Aead.encrypt(key, aad, plaintext));
        } finally {
            Bytes.zeroize(ss);
            Bytes.zeroize(key);
        }
    }
}
