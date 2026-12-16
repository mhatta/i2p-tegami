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

import org.bouncycastle.crypto.SecretWithEncapsulation;
import org.bouncycastle.crypto.digests.SHA3Digest;
import org.bouncycastle.crypto.digests.SHAKEDigest;
import org.bouncycastle.crypto.kems.MLKEMExtractor;
import org.bouncycastle.crypto.kems.MLKEMGenerator;
import org.bouncycastle.crypto.params.MLKEMParameters;
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters;
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters;
import org.bouncycastle.math.ec.rfc7748.X25519;

/**
 * X-Wing hybrid KEM (ML-KEM-768 + X25519), draft-connolly-cfrg-xwing-kem-10
 * (spec section 5.2).
 * <p>
 * This is a direct transcription of the draft's algorithms on top of
 * BouncyCastle's FIPS 203 ML-KEM and RFC 7748 X25519. BouncyCastle also ships an
 * X-Wing implementation, but it draws its randomness internally, so it cannot
 * produce the derandomised encapsulations ({@code eseed}) that the test vectors
 * need; the test suite checks that the two agree.
 * <ul>
 * <li>Decapsulation key: a 32-byte seed, expanded with SHAKE256 to 96 bytes.</li>
 * <li>Encapsulation key: {@code pk_M ‖ pk_X}, 1,216 bytes.</li>
 * <li>Ciphertext: {@code ct_M ‖ ct_X}, 1,120 bytes.</li>
 * <li>Shared secret: {@code SHA3-256(ss_M ‖ ss_X ‖ ct_X ‖ pk_X ‖ XWingLabel)}, 32 bytes.</li>
 * </ul>
 * Following the draft, an X25519 result of all zeros is not rejected: the
 * combiner keeps the shared secret secure as long as ML-KEM is.
 */
public final class XWing {
    public static final int SEED_SIZE = 32;
    public static final int ESEED_SIZE = 64;
    public static final int PUBLIC_KEY_SIZE = 1216;
    public static final int CIPHERTEXT_SIZE = 1120;
    public static final int SHARED_SECRET_SIZE = 32;

    static final int MLKEM_PUBLIC_KEY_SIZE = 1184;
    static final int MLKEM_CIPHERTEXT_SIZE = 1088;
    static final int X25519_SIZE = 32;

    /** {@code XWingLabel}: the ASCII art {@code \./ /^\}, 0x5c2e2f2f5e5c. */
    private static final byte[] XWING_LABEL = {0x5c, 0x2e, 0x2f, 0x2f, 0x5e, 0x5c};

    private static final MLKEMParameters ML_KEM_768 = MLKEMParameters.ml_kem_768;

    private XWing() {
    }

    /** A decapsulation key (the seed) and its encapsulation key. */
    public static final class KeyPair implements Destroyable {
        private final byte[] seed;
        private final byte[] publicKey;
        private volatile boolean destroyed;

        KeyPair(byte[] seed, byte[] publicKey) {
            this.seed = seed;
            this.publicKey = publicKey;
        }

        /** The 32-byte decapsulation key. */
        public byte[] seed() {
            if (destroyed) {
                throw new IllegalStateException("key destroyed");
            }
            return seed.clone();
        }

        /** The 1,216-byte encapsulation key. */
        public byte[] publicKey() {
            return publicKey.clone();
        }

        @Override
        public void destroy() {
            destroyed = true;
            Bytes.zeroize(seed);
        }

        @Override
        public boolean isDestroyed() {
            return destroyed;
        }
    }

    /** The result of encapsulation. */
    public record Encapsulation(byte[] sharedSecret, byte[] ciphertext) {
        public Encapsulation {
            sharedSecret = sharedSecret.clone();
            ciphertext = ciphertext.clone();
        }

        @Override
        public byte[] sharedSecret() {
            return sharedSecret.clone();
        }

        @Override
        public byte[] ciphertext() {
            return ciphertext.clone();
        }
    }

    /** {@code GenerateKeyPair()}: a fresh key pair from the given random source. */
    public static KeyPair generateKeyPair(SecureRandom random) {
        byte[] seed = new byte[SEED_SIZE];
        random.nextBytes(seed);
        try {
            return deriveKeyPair(seed);
        } finally {
            Bytes.zeroize(seed);
        }
    }

    /** {@code GenerateKeyPairDerand(seed)}. */
    public static KeyPair deriveKeyPair(byte[] seed) {
        Expanded e = expand(seed);
        try {
            return new KeyPair(seed.clone(), Bytes.concat(e.pkM, e.pkX));
        } finally {
            e.destroy();
        }
    }

    /** The encapsulation key belonging to a decapsulation key. */
    public static byte[] publicKey(byte[] seed) {
        Expanded e = expand(seed);
        try {
            return Bytes.concat(e.pkM, e.pkX);
        } finally {
            e.destroy();
        }
    }

    /** {@code Encapsulate(pk)}. */
    public static Encapsulation encapsulate(byte[] publicKey, SecureRandom random) {
        byte[] eseed = new byte[ESEED_SIZE];
        random.nextBytes(eseed);
        try {
            return encapsulateDerand(publicKey, eseed);
        } finally {
            Bytes.zeroize(eseed);
        }
    }

    /**
     * {@code EncapsulateDerand(pk, eseed)}. Only for test vectors: production
     * code must use {@link #encapsulate(byte[], SecureRandom)}.
     *
     * @throws IllegalArgumentException if the key has the wrong length or its
     *         ML-KEM part fails the FIPS 203 modulus check
     */
    public static Encapsulation encapsulateDerand(byte[] publicKey, byte[] eseed) {
        checkLength(publicKey, PUBLIC_KEY_SIZE, "public key");
        checkLength(eseed, ESEED_SIZE, "eseed");
        byte[] pkM = Bytes.slice(publicKey, 0, MLKEM_PUBLIC_KEY_SIZE);
        byte[] pkX = Bytes.slice(publicKey, MLKEM_PUBLIC_KEY_SIZE, X25519_SIZE);
        byte[] m = Bytes.slice(eseed, 0, 32);
        byte[] ekX = Bytes.slice(eseed, 32, 32);
        byte[] ctX = new byte[X25519_SIZE];
        byte[] ssX = new byte[X25519_SIZE];
        byte[] ssM = null;
        try {
            X25519.scalarMultBase(ekX, 0, ctX, 0);
            X25519.scalarMult(ekX, 0, pkX, 0, ssX, 0);
            SecretWithEncapsulation enc = MLKEMGenerator.internalGenerateEncapsulated(
                    new MLKEMPublicKeyParameters(ML_KEM_768, pkM), m);
            ssM = enc.getSecret();
            byte[] ctM = enc.getEncapsulation();
            byte[] ss = combiner(ssM, ssX, ctX, pkX);
            try {
                return new Encapsulation(ss, Bytes.concat(ctM, ctX));
            } finally {
                Bytes.zeroize(ss);
            }
        } finally {
            Bytes.zeroize(m);
            Bytes.zeroize(ekX);
            Bytes.zeroize(ssX);
            Bytes.zeroize(ssM);
        }
    }

    /**
     * {@code Decapsulate(ct, sk)}. Never fails for a well-formed ciphertext: like
     * ML-KEM it rejects implicitly, returning an unrelated secret, so a wrong
     * key or a modified ciphertext only shows up when the AEAD tag is checked.
     *
     * @throws IllegalArgumentException if an argument has the wrong length
     */
    public static byte[] decapsulate(byte[] ciphertext, byte[] seed) {
        checkLength(ciphertext, CIPHERTEXT_SIZE, "ciphertext");
        byte[] ctM = Bytes.slice(ciphertext, 0, MLKEM_CIPHERTEXT_SIZE);
        byte[] ctX = Bytes.slice(ciphertext, MLKEM_CIPHERTEXT_SIZE, X25519_SIZE);
        Expanded e = expand(seed);
        byte[] ssX = new byte[X25519_SIZE];
        byte[] ssM = null;
        try {
            ssM = new MLKEMExtractor(e.skM).extractSecret(ctM);
            X25519.scalarMult(e.skX, 0, ctX, 0, ssX, 0);
            return combiner(ssM, ssX, ctX, e.pkX);
        } finally {
            e.destroy();
            Bytes.zeroize(ssX);
            Bytes.zeroize(ssM);
        }
    }

    private static byte[] combiner(byte[] ssM, byte[] ssX, byte[] ctX, byte[] pkX) {
        SHA3Digest sha3 = new SHA3Digest(256);
        sha3.update(ssM, 0, ssM.length);
        sha3.update(ssX, 0, ssX.length);
        sha3.update(ctX, 0, ctX.length);
        sha3.update(pkX, 0, pkX.length);
        sha3.update(XWING_LABEL, 0, XWING_LABEL.length);
        byte[] out = new byte[SHARED_SECRET_SIZE];
        sha3.doFinal(out, 0);
        return out;
    }

    /** The draft's {@code expandDecapsulationKey(seed)}. */
    private static final class Expanded {
        final MLKEMPrivateKeyParameters skM;
        final byte[] skX;
        final byte[] pkM;
        final byte[] pkX;

        Expanded(MLKEMPrivateKeyParameters skM, byte[] skX, byte[] pkM, byte[] pkX) {
            this.skM = skM;
            this.skX = skX;
            this.pkM = pkM;
            this.pkX = pkX;
        }

        void destroy() {
            skM.destroy();
            Bytes.zeroize(skX);
        }
    }

    private static Expanded expand(byte[] seed) {
        checkLength(seed, SEED_SIZE, "seed");
        byte[] expanded = new byte[96];
        SHAKEDigest shake = new SHAKEDigest(256);
        shake.update(seed, 0, seed.length);
        shake.doFinal(expanded, 0, expanded.length);
        byte[] mlkemSeed = Bytes.slice(expanded, 0, 64); // d ‖ z
        byte[] skX = Bytes.slice(expanded, 64, 32);
        try {
            MLKEMPrivateKeyParameters skM = new MLKEMPrivateKeyParameters(ML_KEM_768, mlkemSeed);
            byte[] pkM = skM.getPublicKeyParameters().getEncoded();
            byte[] pkX = new byte[X25519_SIZE];
            X25519.scalarMultBase(skX, 0, pkX, 0);
            return new Expanded(skM, skX, pkM, pkX);
        } finally {
            Bytes.zeroize(expanded);
            Bytes.zeroize(mlkemSeed);
        }
    }

    private static void checkLength(byte[] value, int expected, String what) {
        if (value.length != expected) {
            throw new IllegalArgumentException(what + " must be " + expected + " bytes, got " + value.length);
        }
    }
}
