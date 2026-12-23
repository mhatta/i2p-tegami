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

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;

import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.macs.HMac;
import org.bouncycastle.crypto.params.KeyParameter;

import i2p.tegami.crypto.Aead;
import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.DecryptionException;
import i2p.tegami.crypto.Hkdf;
import i2p.tegami.crypto.Labels;

/**
 * Encrypted local file format (spec section 10.2).
 *
 * <pre>
 * SOF    bytes[4]   "TGef"
 * VER    u8         0x02
 * FSALT  bytes[32]  fresh random value on every write
 * NAME   bytes[144] ChaCha20-Poly1305.Encrypt(NK, 0x00 × 12, AAD, LEN u8 ‖ name ‖ zeros)   128 bytes sealed
 * DATA              ChaCha20-Poly1305.Encrypt(FK, 0x00 × 12, AAD, plaintext)
 *
 * FNAME = HMAC-SHA256(IK, name)                the name on the disk, in hex
 * AAD   = SOF ‖ VER ‖ FNAME
 * IK = HKDF-SHA256(ikm = MK, salt = empty, info = "tegami/store-index/v1", L = 32)
 * NK = HKDF-SHA256(ikm = MK, salt = FSALT, info = "tegami/store-name/v1", L = 32)
 * FK = HKDF-SHA256(ikm = MK, salt = FSALT, info = "tegami/store/v2", L = 32)
 * </pre>
 *
 * A fresh {@code FSALT} gives every write its own keys, so the zero nonce is
 * never reused under one key. The name on the disk tells nothing without
 * {@code MK}, and a file put in the place of another does not open. An old
 * version of the same file does: that is not detected.
 *
 * <p>Version 1 had neither the name nor its place in the seal; it is read
 * only to convert it ({@link #decryptV1}).
 */
public final class StoreCipher {
    public static final int FSALT_SIZE = 32;
    /** Longest name, in UTF-8 bytes. */
    public static final int MAX_NAME = 127;
    private static final int NAME_SIZE = 1 + MAX_NAME;
    /** What comes before the data: enough to read the name of a file. */
    public static final int HEADER_SIZE = 4 + 1 + FSALT_SIZE + NAME_SIZE + Aead.TAG_SIZE; // 181
    public static final int OVERHEAD = HEADER_SIZE + Aead.TAG_SIZE; // 197

    private static final byte[] SOF = {'T', 'G', 'e', 'f'};
    private static final int VERSION = 0x02;
    private static final int VERSION_1 = 0x01;
    private static final int V1_HEADER_SIZE = 4 + 1 + FSALT_SIZE;

    private StoreCipher() {
    }

    /** The name of the file on the disk: {@code FNAME} in hex. */
    public static String diskName(MasterKey mk, String name) {
        return Bytes.toHex(fname(mk, name));
    }

    /** Encrypts the contents of the file {@code name} with a fresh {@code FSALT}. */
    public static byte[] encrypt(MasterKey mk, String name, byte[] plaintext, SecureRandom random) {
        byte[] fsalt = new byte[FSALT_SIZE];
        random.nextBytes(fsalt);
        return encryptDerand(mk, name, fsalt, plaintext);
    }

    /** {@link #encrypt} with a given {@code FSALT}. Only for test vectors. */
    public static byte[] encryptDerand(MasterKey mk, String name, byte[] fsalt, byte[] plaintext) {
        if (fsalt.length != FSALT_SIZE) {
            throw new IllegalArgumentException("FSALT must be 32 bytes");
        }
        byte[] n = nameBytes(name);
        byte[] padded = new byte[NAME_SIZE];
        padded[0] = (byte) n.length;
        System.arraycopy(n, 0, padded, 1, n.length);
        byte[] aad = aad(fname(mk, name));
        byte[] nk = fileKey(mk, fsalt, Labels.STORE_NAME);
        byte[] fk = fileKey(mk, fsalt, Labels.STORE);
        try {
            return Bytes.concat(SOF, Bytes.u8(VERSION), fsalt, Aead.encrypt(nk, aad, padded),
                    Aead.encrypt(fk, aad, plaintext));
        } finally {
            Bytes.zeroize(nk);
            Bytes.zeroize(fk);
        }
    }

    /**
     * Decrypts the contents of the file {@code name}.
     *
     * @throws DecryptionException if the header is wrong, the master key is wrong
     *         (e.g. a wrong password), the file was modified, or it is another file
     */
    public static byte[] decrypt(MasterKey mk, String name, byte[] file) throws DecryptionException {
        check(file, VERSION, OVERHEAD);
        byte[] fk = fileKey(mk, Bytes.slice(file, 5, FSALT_SIZE), Labels.STORE);
        try {
            return Aead.decrypt(fk, aad(fname(mk, name)), Bytes.slice(file, HEADER_SIZE, file.length - HEADER_SIZE));
        } finally {
            Bytes.zeroize(fk);
        }
    }

    /**
     * The name of a file, from its first {@link #HEADER_SIZE} bytes and what
     * it is called on the disk.
     */
    public static String name(MasterKey mk, String diskName, byte[] header) throws DecryptionException {
        check(header, VERSION, HEADER_SIZE);
        byte[] fname;
        try {
            fname = java.util.HexFormat.of().parseHex(diskName);
        } catch (IllegalArgumentException e) {
            throw new DecryptionException("not a store file name");
        }
        byte[] nk = fileKey(mk, Bytes.slice(header, 5, FSALT_SIZE), Labels.STORE_NAME);
        byte[] plain;
        try {
            plain = Aead.decrypt(nk, aad(fname), Bytes.slice(header, V1_HEADER_SIZE, HEADER_SIZE - V1_HEADER_SIZE));
        } finally {
            Bytes.zeroize(nk);
        }
        if (plain[0] < 0) {
            throw new DecryptionException("bad name length");
        }
        String name = new String(plain, 1, plain[0], StandardCharsets.UTF_8);
        if (!Arrays.equals(fname, fname(mk, name))) {
            throw new DecryptionException("the name does not belong to this file");
        }
        return name;
    }

    /** Whether the data starts with the {@code TGef} header. */
    public static boolean isEncrypted(byte[] file) {
        return file.length >= SOF.length && Arrays.equals(Bytes.slice(file, 0, 4), SOF);
    }

    // ---- version 1

    /** Whether this is a file of version 1. */
    public static boolean isV1(byte[] file) {
        return isEncrypted(file) && file.length > 4 && file[4] == VERSION_1;
    }

    /** Decrypts a file of version 1, to convert it. */
    public static byte[] decryptV1(MasterKey mk, byte[] file) throws DecryptionException {
        check(file, VERSION_1, V1_HEADER_SIZE + Aead.TAG_SIZE);
        byte[] fk = fileKey(mk, Bytes.slice(file, 5, FSALT_SIZE), Labels.STORE_V1);
        try {
            return Aead.decrypt(fk, Bytes.slice(file, 0, 5),
                    Bytes.slice(file, V1_HEADER_SIZE, file.length - V1_HEADER_SIZE));
        } finally {
            Bytes.zeroize(fk);
        }
    }

    // ----

    private static void check(byte[] file, int version, int min) throws DecryptionException {
        if (file.length < min) {
            throw new DecryptionException("file too short");
        }
        if (!isEncrypted(file)) {
            throw new DecryptionException("not a Tegami encrypted file");
        }
        if ((file[4] & 0xFF) != version) {
            throw new DecryptionException("unsupported file version " + (file[4] & 0xFF));
        }
    }

    private static byte[] aad(byte[] fname) {
        return Bytes.concat(SOF, Bytes.u8(VERSION), fname);
    }

    private static byte[] nameBytes(String name) {
        byte[] n = name.getBytes(StandardCharsets.UTF_8);
        if (n.length == 0 || n.length > MAX_NAME) {
            throw new IllegalArgumentException("a file name has 1 to " + MAX_NAME + " bytes");
        }
        return n;
    }

    private static byte[] fname(MasterKey mk, String name) {
        byte[] n = nameBytes(name);
        byte[] ik = fileKey(mk, new byte[0], Labels.STORE_INDEX);
        try {
            HMac mac = new HMac(new SHA256Digest());
            mac.init(new KeyParameter(ik));
            mac.update(n, 0, n.length);
            byte[] out = new byte[mac.getMacSize()];
            mac.doFinal(out, 0);
            return out;
        } finally {
            Bytes.zeroize(ik);
        }
    }

    private static byte[] fileKey(MasterKey mk, byte[] salt, String label) {
        byte[] ikm = mk.bytes();
        try {
            return Hkdf.key(ikm, salt, label);
        } finally {
            Bytes.zeroize(ikm);
        }
    }
}
