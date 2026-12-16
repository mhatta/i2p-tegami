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

import javax.security.auth.Destroyable;

import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;

import i2p.tegami.crypto.Bytes;

/**
 * The master key {@code MK} from which every per-file key is derived (spec section 10.1).
 * <p>
 * With a password: {@code MK = Argon2id(password, SALT, m, t, p, 32 bytes)}.
 * Without one, {@code MK} is random and SHOULD live in the platform key store;
 * that case is handled by the platform layer, which uses {@link #random}.
 * <p>
 * Corresponds to I2P-Bote's {@code DerivedKey}.
 */
public final class MasterKey implements Destroyable {
    public static final int SIZE = 32;

    private final byte[] key;
    private final KdfParameters parameters;
    private volatile boolean destroyed;

    private MasterKey(byte[] key, KdfParameters parameters) {
        this.key = key;
        this.parameters = parameters;
    }

    /**
     * Derives {@code MK} from a password. The password is taken as UTF-8 bytes
     * so that every platform derives the same key from the same characters.
     */
    public static MasterKey derive(byte[] password, KdfParameters params) {
        Argon2Parameters a = new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(params.memoryKiB())
                .withIterations(params.iterations())
                .withParallelism(params.parallelism())
                .withSalt(params.salt())
                .build();
        Argon2BytesGenerator gen = new Argon2BytesGenerator();
        gen.init(a);
        byte[] out = new byte[SIZE];
        gen.generateBytes(password, out);
        return new MasterKey(out, params);
    }

    /** A random master key for the password-less mode. */
    public static MasterKey random(SecureRandom random) {
        byte[] out = new byte[SIZE];
        random.nextBytes(out);
        return new MasterKey(out, null);
    }

    /** Wraps raw key bytes, e.g. read back from a platform key store. */
    public static MasterKey ofBytes(byte[] key) {
        if (key.length != SIZE) {
            throw new IllegalArgumentException("master key must be 32 bytes");
        }
        return new MasterKey(key.clone(), null);
    }

    /** The parameters it was derived with, or {@code null} for a random key. */
    public KdfParameters parameters() {
        return parameters;
    }

    /** The raw key. Callers must zeroize the copy when done. */
    public byte[] bytes() {
        if (destroyed) {
            throw new IllegalStateException("master key destroyed");
        }
        return key.clone();
    }

    @Override
    public void destroy() {
        destroyed = true;
        Bytes.zeroize(key);
    }

    @Override
    public boolean isDestroyed() {
        return destroyed;
    }
}
