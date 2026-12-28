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
 * ChaCha20-Poly1305 with a nonce of the caller's, for the one place where a
 * key is used more than once: the pieces of a backup. A nonce must never be
 * used twice with one key.
 */
public final class NoncedAead {
    public static final int TAG_SIZE = Aead.TAG_SIZE;

    private NoncedAead() {
    }

    public static byte[] encrypt(byte[] key, byte[] nonce, byte[] aad, byte[] plaintext) {
        return Aead.encrypt(key, nonce, aad, plaintext);
    }

    public static byte[] decrypt(byte[] key, byte[] nonce, byte[] aad, byte[] ciphertext) throws DecryptionException {
        return Aead.decrypt(key, nonce, aad, ciphertext);
    }
}
