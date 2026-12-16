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

import java.io.IOException;
import java.security.SecureRandom;

import i2p.tegami.crypto.Bytes;

/**
 * Argon2id parameters and salt for the master key, as stored in the unencrypted
 * {@code derivparams} file (spec section 10.1).
 * <p>
 * Layout (spec section 10.1), 34 bytes:
 *
 * <pre>
 * MAGIC  bytes[4]  "TGdp"
 * VER    u8        0x01
 * ALG    u8        0x01 = Argon2id (version 0x13)
 * M      u32       memory in KiB
 * T      u32       passes
 * P      u32       lanes
 * SALT   bytes[16]
 * </pre>
 *
 * Because the file is not authenticated, the parameters are range-checked on
 * read so that a tampered file cannot make key derivation exhaust memory or CPU.
 * A tampered salt only yields a wrong key, which the AEAD tag of every stored
 * file detects.
 * <p>
 * Corresponds to I2P-Bote's {@code SCryptParameters} plus the salt it kept in
 * the same file.
 */
public record KdfParameters(int memoryKiB, int iterations, int parallelism, byte[] salt) {
    public static final int SALT_SIZE = 16;
    public static final int ENCODED_SIZE = 4 + 1 + 1 + 4 + 4 + 4 + SALT_SIZE; // 34

    /** Reference defaults: m = 65,536 KiB, t = 3, p = 1 (spec 10.1, pending measurement on Android). */
    public static final int DEFAULT_MEMORY_KIB = 65_536;
    public static final int DEFAULT_ITERATIONS = 3;
    public static final int DEFAULT_PARALLELISM = 1;

    /** Upper bounds accepted when reading a file: 4 GiB, 16 passes, 16 lanes. */
    public static final int MAX_MEMORY_KIB = 4 * 1024 * 1024;
    public static final int MAX_ITERATIONS = 16;
    public static final int MAX_PARALLELISM = 16;

    private static final byte[] MAGIC = {'T', 'G', 'd', 'p'};
    private static final int VERSION = 0x01;
    private static final int ALG_ARGON2ID = 0x01;

    public KdfParameters {
        if (parallelism < 1 || parallelism > MAX_PARALLELISM) {
            throw new IllegalArgumentException("parallelism out of range: " + parallelism);
        }
        if (iterations < 1 || iterations > MAX_ITERATIONS) {
            throw new IllegalArgumentException("iterations out of range: " + iterations);
        }
        if (memoryKiB < 8 * parallelism || memoryKiB > MAX_MEMORY_KIB) {
            throw new IllegalArgumentException("memory out of range: " + memoryKiB);
        }
        if (salt.length != SALT_SIZE) {
            throw new IllegalArgumentException("salt must be 16 bytes");
        }
        salt = salt.clone();
    }

    /** Default parameters with a fresh salt. */
    public static KdfParameters generateDefault(SecureRandom random) {
        byte[] salt = new byte[SALT_SIZE];
        random.nextBytes(salt);
        return new KdfParameters(DEFAULT_MEMORY_KIB, DEFAULT_ITERATIONS, DEFAULT_PARALLELISM, salt);
    }

    @Override
    public byte[] salt() {
        return salt.clone();
    }

    /** Whether the cost parameters (not the salt) are equal. */
    public boolean sameCost(KdfParameters other) {
        return memoryKiB == other.memoryKiB && iterations == other.iterations && parallelism == other.parallelism;
    }

    public byte[] encode() {
        return Bytes.concat(MAGIC, Bytes.u8(VERSION), Bytes.u8(ALG_ARGON2ID),
                Bytes.u32(memoryKiB), Bytes.u32(iterations), Bytes.u32(parallelism), salt);
    }

    public static KdfParameters decode(byte[] data) throws IOException {
        if (data.length != ENCODED_SIZE) {
            throw new IOException("derivparams: wrong length " + data.length);
        }
        if (!java.util.Arrays.equals(Bytes.slice(data, 0, 4), MAGIC)) {
            throw new IOException("derivparams: bad magic");
        }
        if ((data[4] & 0xFF) != VERSION) {
            throw new IOException("derivparams: unsupported version " + (data[4] & 0xFF));
        }
        if ((data[5] & 0xFF) != ALG_ARGON2ID) {
            throw new IOException("derivparams: unsupported algorithm " + (data[5] & 0xFF));
        }
        long m = Bytes.readU32(data, 6);
        long t = Bytes.readU32(data, 10);
        long p = Bytes.readU32(data, 14);
        if (m > MAX_MEMORY_KIB || t > MAX_ITERATIONS || p > MAX_PARALLELISM) {
            throw new IOException("derivparams: parameters out of range");
        }
        try {
            return new KdfParameters((int) m, (int) t, (int) p, Bytes.slice(data, 18, SALT_SIZE));
        } catch (IllegalArgumentException e) {
            throw new IOException("derivparams: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof KdfParameters k && sameCost(k) && java.util.Arrays.equals(salt, k.salt);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(memoryKiB, iterations, parallelism, java.util.Arrays.hashCode(salt));
    }

    @Override
    public String toString() {
        return "Argon2id(m=" + memoryKiB + " KiB, t=" + iterations + ", p=" + parallelism + ")";
    }
}
