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

package i2p.tegami.crypto.store;

import java.security.SecureRandom;

import i2p.tegami.crypto.Aead;
import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.DecryptionException;
import i2p.tegami.crypto.Hkdf;
import i2p.tegami.crypto.Labels;

/**
 * Encrypted local file format (spec section 10.2).
 *
 * <pre>
 * SOF    bytes[4]  "TGef"
 * VER    u8        0x01
 * FSALT  bytes[32] fresh random value on every write
 * DATA   ChaCha20-Poly1305.Encrypt(FK, 0x00 × 12, SOF ‖ VER, plaintext)
 *
 * FK = HKDF-SHA256(ikm = MK, salt = FSALT, info = "tegami/store/v1", L = 32)
 * </pre>
 *
 * A fresh {@code FSALT} gives every write its own key, so the zero nonce is
 * never reused under one key. Replaces I2P-Bote's {@code IBef} format
 * (scrypt + AES-256-CBC without authentication).
 */
public final class StoreCipher {
    public static final int FSALT_SIZE = 32;
    public static final int HEADER_SIZE = 4 + 1 + FSALT_SIZE; // 37
    public static final int OVERHEAD = HEADER_SIZE + Aead.TAG_SIZE; // 53

    private static final byte[] SOF = {'T', 'G', 'e', 'f'};
    private static final int VERSION = 0x01;
    private static final byte[] AAD = Bytes.concat(SOF, Bytes.u8(VERSION));

    private StoreCipher() {
    }

    /** Encrypts file contents with a fresh {@code FSALT}. */
    public static byte[] encrypt(MasterKey mk, byte[] plaintext, SecureRandom random) {
        byte[] fsalt = new byte[FSALT_SIZE];
        random.nextBytes(fsalt);
        return encryptDerand(mk, fsalt, plaintext);
    }

    /** {@link #encrypt} with a given {@code FSALT}. Only for test vectors. */
    public static byte[] encryptDerand(MasterKey mk, byte[] fsalt, byte[] plaintext) {
        if (fsalt.length != FSALT_SIZE) {
            throw new IllegalArgumentException("FSALT must be 32 bytes");
        }
        byte[] fk = fileKey(mk, fsalt);
        try {
            return Bytes.concat(AAD, fsalt, Aead.encrypt(fk, AAD, plaintext));
        } finally {
            Bytes.zeroize(fk);
        }
    }

    /**
     * Decrypts file contents.
     *
     * @throws DecryptionException if the header is wrong, the master key is wrong
     *         (e.g. a wrong password) or the file was modified
     */
    public static byte[] decrypt(MasterKey mk, byte[] file) throws DecryptionException {
        if (file.length < OVERHEAD) {
            throw new DecryptionException("file too short");
        }
        if (!java.util.Arrays.equals(Bytes.slice(file, 0, 4), SOF)) {
            throw new DecryptionException("not a Tegami encrypted file");
        }
        if ((file[4] & 0xFF) != VERSION) {
            throw new DecryptionException("unsupported file version " + (file[4] & 0xFF));
        }
        byte[] fsalt = Bytes.slice(file, 5, FSALT_SIZE);
        byte[] fk = fileKey(mk, fsalt);
        try {
            return Aead.decrypt(fk, AAD, Bytes.slice(file, HEADER_SIZE, file.length - HEADER_SIZE));
        } finally {
            Bytes.zeroize(fk);
        }
    }

    /** Whether the data starts with the {@code TGef} header. */
    public static boolean isEncrypted(byte[] file) {
        return file.length >= SOF.length && java.util.Arrays.equals(Bytes.slice(file, 0, 4), SOF);
    }

    static byte[] fileKey(MasterKey mk, byte[] fsalt) {
        byte[] ikm = mk.bytes();
        try {
            return Hkdf.key(ikm, fsalt, Labels.STORE);
        } finally {
            Bytes.zeroize(ikm);
        }
    }
}
