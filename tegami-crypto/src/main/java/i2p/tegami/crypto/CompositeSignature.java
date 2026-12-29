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

import org.bouncycastle.crypto.CryptoException;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.params.MLDSAParameters;
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters;
import org.bouncycastle.crypto.params.MLDSAPublicKeyParameters;
import org.bouncycastle.crypto.params.ParametersWithRandom;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.bouncycastle.crypto.signers.MLDSASigner;

/**
 * Composite Ed25519 + ML-DSA-65 signature (spec section 5.3).
 *
 * <pre>
 * M'  = "tegami/sig/v1" ‖ u8(len(ctx)) ‖ ctx ‖ M
 * SIG = Ed25519.Sign(sk_ED, M') ‖ ML-DSA-65.Sign(sk_MLDSA, M', context = empty)   // 64 + 3,309
 * </pre>
 *
 * Ed25519 is pure RFC 8032 Ed25519; ML-DSA-65 is pure FIPS 204 ML-DSA in its
 * hedged (randomised) form. A signature is valid only if both halves verify.
 * <p>
 * The private key is stored as two 32-byte seeds: the RFC 8032 private key and
 * the FIPS 204 key generation seed {@code ξ}.
 */
public final class CompositeSignature {
    public static final int ED25519_PUBLIC_KEY_SIZE = 32;
    public static final int MLDSA_PUBLIC_KEY_SIZE = 1952;
    public static final int PUBLIC_KEY_SIZE = ED25519_PUBLIC_KEY_SIZE + MLDSA_PUBLIC_KEY_SIZE; // 1,984
    public static final int ED25519_SIGNATURE_SIZE = 64;
    public static final int MLDSA_SIGNATURE_SIZE = 3309;
    public static final int SIGNATURE_SIZE = ED25519_SIGNATURE_SIZE + MLDSA_SIGNATURE_SIZE; // 3,373
    public static final int SEED_SIZE = 32;
    public static final int PRIVATE_KEY_SIZE = 2 * SEED_SIZE;

    private static final MLDSAParameters ML_DSA_65 = MLDSAParameters.ml_dsa_65;

    private CompositeSignature() {
    }

    /** The two public keys. {@link #encoded()} is {@code SIGPK_ED ‖ SIGPK_MLDSA}, as in the key bundle. */
    public static final class PublicKey {
        private final byte[] ed25519;
        private final byte[] mldsa;

        private PublicKey(byte[] ed25519, byte[] mldsa) {
            this.ed25519 = ed25519;
            this.mldsa = mldsa;
        }

        /** Parses {@code SIGPK_ED ‖ SIGPK_MLDSA} (1,984 bytes). */
        public static PublicKey decode(byte[] encoded) {
            if (encoded.length != PUBLIC_KEY_SIZE) {
                throw new IllegalArgumentException("composite public key must be " + PUBLIC_KEY_SIZE + " bytes");
            }
            return of(Bytes.slice(encoded, 0, ED25519_PUBLIC_KEY_SIZE),
                    Bytes.slice(encoded, ED25519_PUBLIC_KEY_SIZE, MLDSA_PUBLIC_KEY_SIZE));
        }

        /** Builds a key from the two halves, as they appear in separate fields of the key bundle. */
        public static PublicKey of(byte[] ed25519, byte[] mldsa) {
            if (ed25519.length != ED25519_PUBLIC_KEY_SIZE || mldsa.length != MLDSA_PUBLIC_KEY_SIZE) {
                throw new IllegalArgumentException("wrong public key length");
            }
            return new PublicKey(ed25519.clone(), mldsa.clone());
        }

        public byte[] ed25519() {
            return ed25519.clone();
        }

        public byte[] mldsa() {
            return mldsa.clone();
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof PublicKey k && java.util.Arrays.equals(encoded(), k.encoded());
        }

        @Override
        public int hashCode() {
            return java.util.Arrays.hashCode(encoded());
        }

        public byte[] encoded() {
            return Bytes.concat(ed25519, mldsa);
        }
    }

    /** The private key, held as its two seeds. */
    public static final class PrivateKey implements Destroyable {
        private final byte[] ed25519Seed;
        private final byte[] mldsaSeed;
        private final PublicKey publicKey;
        private volatile boolean destroyed;

        private PrivateKey(byte[] ed25519Seed, byte[] mldsaSeed) {
            this.ed25519Seed = ed25519Seed;
            this.mldsaSeed = mldsaSeed;
            byte[] edPub = new Ed25519PrivateKeyParameters(ed25519Seed).generatePublicKey().getEncoded();
            MLDSAPrivateKeyParameters mldsa = mldsaKey();
            try {
                this.publicKey = new PublicKey(edPub, mldsa.getPublicKey());
            } finally {
                mldsa.destroy();
            }
        }

        /** Derives the key pair from the two 32-byte seeds. */
        public static PrivateKey fromSeeds(byte[] ed25519Seed, byte[] mldsaSeed) {
            if (ed25519Seed.length != SEED_SIZE || mldsaSeed.length != SEED_SIZE) {
                throw new IllegalArgumentException("seeds must be 32 bytes each");
            }
            return new PrivateKey(ed25519Seed.clone(), mldsaSeed.clone());
        }

        /** Parses the 64-byte form written by {@link #encoded()}. */
        public static PrivateKey decode(byte[] encoded) {
            if (encoded.length != PRIVATE_KEY_SIZE) {
                throw new IllegalArgumentException("composite private key must be " + PRIVATE_KEY_SIZE + " bytes");
            }
            return new PrivateKey(Bytes.slice(encoded, 0, SEED_SIZE), Bytes.slice(encoded, SEED_SIZE, SEED_SIZE));
        }

        /** {@code ed25519Seed ‖ mldsaSeed}. Secret: store only through the encrypted store. */
        public byte[] encoded() {
            checkLive();
            return Bytes.concat(ed25519Seed, mldsaSeed);
        }

        public PublicKey publicKey() {
            return publicKey;
        }

        private Ed25519PrivateKeyParameters ed25519Key() {
            checkLive();
            return new Ed25519PrivateKeyParameters(ed25519Seed);
        }

        private MLDSAPrivateKeyParameters mldsaKey() {
            checkLive();
            // BouncyCastle keeps a reference to the seed array it is given and zeroizes it on
            // destroy(), so it must get its own copy.
            return new MLDSAPrivateKeyParameters(ML_DSA_65, mldsaSeed.clone());
        }

        private void checkLive() {
            if (destroyed) {
                throw new IllegalStateException("key destroyed");
            }
        }

        @Override
        public void destroy() {
            destroyed = true;
            Bytes.zeroize(ed25519Seed);
            Bytes.zeroize(mldsaSeed);
        }

        @Override
        public boolean isDestroyed() {
            return destroyed;
        }
    }

    /** Generates a new key pair. */
    public static PrivateKey generate(SecureRandom random) {
        byte[] ed = new byte[SEED_SIZE];
        byte[] ml = new byte[SEED_SIZE];
        random.nextBytes(ed);
        random.nextBytes(ml);
        try {
            return PrivateKey.fromSeeds(ed, ml);
        } finally {
            Bytes.zeroize(ed);
            Bytes.zeroize(ml);
        }
    }

    /**
     * Builds {@code M'}.
     *
     * @param ctx one of {@link Labels#CTX_BUNDLE}, {@link Labels#CTX_MAIL}, {@link Labels#CTX_NODE}
     *            (any ASCII string of 1–255 characters is accepted)
     */
    public static byte[] messagePrime(String ctx, byte[] message) {
        byte[] c = Bytes.ascii(ctx);
        if (c.length == 0 || c.length > 255) {
            throw new IllegalArgumentException("context label must be 1..255 ASCII characters");
        }
        return Bytes.concat(Bytes.ascii(Labels.SIG), Bytes.u8(c.length), c, message);
    }

    /** Signs with hedged ML-DSA. This is what the protocol uses. */
    public static byte[] sign(PrivateKey key, String ctx, byte[] message, SecureRandom random) {
        if (random == null) {
            throw new IllegalArgumentException("random must not be null; use signDeterministic for test vectors");
        }
        return doSign(key, ctx, message, random);
    }

    /**
     * Signs with the deterministic variant of ML-DSA (FIPS 204, {@code rnd} = 32 zero bytes).
     * Both variants verify identically; this one exists only so that test vectors are reproducible.
     */
    public static byte[] signDeterministic(PrivateKey key, String ctx, byte[] message) {
        return doSign(key, ctx, message, null);
    }

    private static byte[] doSign(PrivateKey key, String ctx, byte[] message, SecureRandom random) {
        byte[] mp = messagePrime(ctx, message);

        Ed25519Signer ed = new Ed25519Signer();
        ed.init(true, key.ed25519Key());
        ed.update(mp, 0, mp.length);
        byte[] sigEd = ed.generateSignature();

        MLDSAPrivateKeyParameters mlKey = key.mldsaKey();
        try {
            MLDSASigner ml = new MLDSASigner();
            ml.init(true, random == null ? mlKey : new ParametersWithRandom(mlKey, random));
            ml.update(mp, 0, mp.length);
            byte[] sigMl = ml.generateSignature();
            return Bytes.concat(sigEd, sigMl);
        } catch (CryptoException e) {
            throw new IllegalStateException("ML-DSA signing failed", e);
        } finally {
            mlKey.destroy();
        }
    }

    /**
     * Verifies a composite signature. Returns {@code true} only if both the
     * Ed25519 and the ML-DSA-65 signature are valid for {@code M'}.
     */
    public static boolean verify(PublicKey key, String ctx, byte[] message, byte[] signature) {
        if (signature.length != SIGNATURE_SIZE) {
            return false;
        }
        byte[] mp = messagePrime(ctx, message);

        Ed25519Signer ed = new Ed25519Signer();
        try {
            ed.init(false, new Ed25519PublicKeyParameters(key.ed25519));
        } catch (IllegalArgumentException e) {
            return false;
        }
        ed.update(mp, 0, mp.length);
        boolean okEd = ed.verifySignature(Bytes.slice(signature, 0, ED25519_SIGNATURE_SIZE));

        MLDSASigner ml = new MLDSASigner();
        try {
            ml.init(false, new MLDSAPublicKeyParameters(ML_DSA_65, key.mldsa));
        } catch (IllegalArgumentException e) {
            return false;
        }
        ml.update(mp, 0, mp.length);
        boolean okMl = ml.verifySignature(Bytes.slice(signature, ED25519_SIGNATURE_SIZE, MLDSA_SIGNATURE_SIZE));

        // Evaluate both halves before combining, so timing does not reveal which half failed.
        return okEd & okMl;
    }
}
