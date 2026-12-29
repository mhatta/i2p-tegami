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

import javax.security.auth.Destroyable;

import org.bouncycastle.crypto.generators.SLHDSAKeyPairGenerator;
import org.bouncycastle.crypto.params.ParametersWithRandom;
import org.bouncycastle.crypto.params.SLHDSAParameters;
import org.bouncycastle.crypto.params.SLHDSAPrivateKeyParameters;
import org.bouncycastle.crypto.params.SLHDSAPublicKeyParameters;
import org.bouncycastle.crypto.signers.SLHDSASigner;

/**
 * An identity's reserve key (spec section 3.1): an SLH-DSA-SHA2-192s key
 * (FIPS 205) that the address commits to, but that signs nothing in everyday
 * use. It is there so that the signing keys can be replaced one day without
 * a new address, should they be stolen or their algorithms be broken.
 *
 * <pre>
 * SK.seed ‖ SK.prf ‖ PK.seed = HKDF(seed, no salt, "tegami/reserve/v2")[72]
 * RH = H("tegami/rkey/v2", RALG ‖ RPK)
 * </pre>
 */
public final class ReserveKey implements Destroyable {
    /** {@code RALG} of SLH-DSA-SHA2-192s. */
    public static final int ALGORITHM = 0x01;
    public static final int SEED_SIZE = 32;
    public static final int PUBLIC_KEY_SIZE = 48;
    public static final int HASH_SIZE = 32;

    public static final int SIGNATURE_SIZE = 16_224;

    private static final int N = 24;

    private final byte[] seed;
    private final byte[] publicKey;
    private volatile boolean destroyed;

    private ReserveKey(byte[] seed, byte[] publicKey) {
        this.seed = seed;
        this.publicKey = publicKey;
    }

    public static ReserveKey generate(SecureRandom random) {
        byte[] seed = new byte[SEED_SIZE];
        random.nextBytes(seed);
        return new ReserveKey(seed, publicKey(seed));
    }

    /** The key pair of a 32-byte seed. Computes the public key, which takes about 0.1 s on a PC. */
    public static ReserveKey fromSeed(byte[] seed) {
        checkLength(seed, SEED_SIZE);
        return new ReserveKey(seed.clone(), publicKey(seed));
    }

    /** A key pair whose public key was kept along with the seed, to save computing it. */
    public static ReserveKey of(byte[] seed, byte[] publicKey) {
        checkLength(seed, SEED_SIZE);
        checkLength(publicKey, PUBLIC_KEY_SIZE);
        return new ReserveKey(seed.clone(), publicKey.clone());
    }

    /** The public half alone, when the seed is kept elsewhere: {@link #hasSeed} is false. */
    public static ReserveKey publicOnly(byte[] publicKey) {
        checkLength(publicKey, PUBLIC_KEY_SIZE);
        return new ReserveKey(null, publicKey.clone());
    }

    /** Whether it can sign. */
    public boolean hasSeed() {
        return seed != null && !destroyed;
    }

    /**
     * Signs with SLH-DSA; takes about a second on a PC.
     *
     * @param random for the hedged variant, or {@code null} for the deterministic one (test vectors only)
     */
    public byte[] sign(byte[] message, SecureRandom random) {
        byte[] s = seed();
        SLHDSAPrivateKeyParameters sk = privateKey(s);
        try {
            SLHDSASigner signer = new SLHDSASigner();
            signer.init(true, random == null ? sk : new ParametersWithRandom(sk, random));
            return signer.generateSignature(message);
        } finally {
            Bytes.zeroize(s);
            sk.destroy();
        }
    }

    /** Checks a signature of {@link #sign}. */
    public static boolean verify(byte[] publicKey, byte[] message, byte[] signature) {
        checkLength(publicKey, PUBLIC_KEY_SIZE);
        if (signature.length != SIGNATURE_SIZE) {
            return false;
        }
        SLHDSASigner signer = new SLHDSASigner();
        signer.init(false, new SLHDSAPublicKeyParameters(SLHDSAParameters.sha2_192s, publicKey));
        return signer.verifySignature(message, signature);
    }

    private static void checkLength(byte[] b, int length) {
        if (b.length != length) {
            throw new IllegalArgumentException("must be " + length + " bytes");
        }
    }

    private static byte[] publicKey(byte[] seed) {
        SLHDSAPrivateKeyParameters sk = privateKey(seed);
        try {
            return sk.getEncodedPublicKey();
        } finally {
            sk.destroy();
        }
    }

    static SLHDSAPrivateKeyParameters privateKey(byte[] seed) {
        byte[] s = Hkdf.sha256(seed, new byte[0], Bytes.ascii(Labels.RESERVE), 3 * N);
        try {
            SLHDSAKeyPairGenerator gen = new SLHDSAKeyPairGenerator();
            gen.init(new org.bouncycastle.crypto.params.SLHDSAKeyGenerationParameters(null,
                    SLHDSAParameters.sha2_192s));
            return (SLHDSAPrivateKeyParameters) gen.internalGenerateKeyPair(Bytes.slice(s, 0, N),
                    Bytes.slice(s, N, N), Bytes.slice(s, 2 * N, N)).getPrivate();
        } finally {
            Bytes.zeroize(s);
        }
    }

    /** {@code RH} of an SLH-DSA-SHA2-192s public key. */
    public static byte[] hash(byte[] publicKey) {
        checkLength(publicKey, PUBLIC_KEY_SIZE);
        return Hashes.h(Labels.RKEY, Bytes.u8(ALGORITHM), publicKey);
    }

    /** {@code RH}. */
    public byte[] hash() {
        return hash(publicKey);
    }

    /** {@code RPK}. */
    public byte[] publicKey() {
        return publicKey.clone();
    }

    /** Secret: store only through the encrypted store. */
    public byte[] seed() {
        if (destroyed) {
            throw new IllegalStateException("key destroyed");
        }
        if (seed == null) {
            throw new IllegalStateException("only the public half is here");
        }
        return seed.clone();
    }

    @Override
    public void destroy() {
        destroyed = true;
        if (seed != null) {
            Bytes.zeroize(seed);
        }
    }

    @Override
    public boolean isDestroyed() {
        return destroyed;
    }
}
