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

import org.bouncycastle.crypto.InvalidCipherTextException;
import org.bouncycastle.crypto.modes.ChaCha20Poly1305;
import org.bouncycastle.crypto.params.AEADParameters;
import org.bouncycastle.crypto.params.KeyParameter;

/**
 * ChaCha20-Poly1305 (RFC 8439).
 * <p>
 * The protocol only ever uses each key once (every key comes from a fresh KEM
 * encapsulation, a one-time return-path key or a fresh per-file salt), so the
 * public methods fix the nonce at twelve zero bytes as the spec prescribes
 * (sections 5.4, 5.5, 10.2). The general form is package-private and exists for
 * the RFC test vectors, and for {@link NoncedAead}.
 */
public final class Aead {
    public static final int KEY_SIZE = 32;
    public static final int NONCE_SIZE = 12;
    public static final int TAG_SIZE = 16;

    private static final byte[] ZERO_NONCE = new byte[NONCE_SIZE];

    private Aead() {
    }

    /** Encrypts with the all-zero nonce. Returns {@code ciphertext ‖ tag}. The key must be single-use. */
    public static byte[] encrypt(byte[] key, byte[] aad, byte[] plaintext) {
        return encrypt(key, ZERO_NONCE, aad, plaintext);
    }

    /** Decrypts {@code ciphertext ‖ tag} with the all-zero nonce. */
    public static byte[] decrypt(byte[] key, byte[] aad, byte[] ciphertext) throws DecryptionException {
        return decrypt(key, ZERO_NONCE, aad, ciphertext);
    }

    static byte[] encrypt(byte[] key, byte[] nonce, byte[] aad, byte[] plaintext) {
        ChaCha20Poly1305 c = init(true, key, nonce, aad);
        byte[] out = new byte[c.getOutputSize(plaintext.length)];
        int n = c.processBytes(plaintext, 0, plaintext.length, out, 0);
        try {
            c.doFinal(out, n);
        } catch (InvalidCipherTextException e) {
            throw new IllegalStateException(e); // cannot happen when encrypting
        }
        return out;
    }

    static byte[] decrypt(byte[] key, byte[] nonce, byte[] aad, byte[] ciphertext) throws DecryptionException {
        if (ciphertext.length < TAG_SIZE) {
            throw new DecryptionException("ciphertext shorter than the tag");
        }
        ChaCha20Poly1305 c = init(false, key, nonce, aad);
        byte[] out = new byte[c.getOutputSize(ciphertext.length)];
        int n = c.processBytes(ciphertext, 0, ciphertext.length, out, 0);
        try {
            c.doFinal(out, n);
        } catch (InvalidCipherTextException e) {
            Bytes.zeroize(out);
            throw new DecryptionException("authentication failed", e);
        }
        return out;
    }

    private static ChaCha20Poly1305 init(boolean encrypt, byte[] key, byte[] nonce, byte[] aad) {
        if (key.length != KEY_SIZE) {
            throw new IllegalArgumentException("key must be 32 bytes");
        }
        if (nonce.length != NONCE_SIZE) {
            throw new IllegalArgumentException("nonce must be 12 bytes");
        }
        ChaCha20Poly1305 c = new ChaCha20Poly1305();
        c.init(encrypt, new AEADParameters(new KeyParameter(key), TAG_SIZE * 8, nonce, aad));
        return c;
    }
}
