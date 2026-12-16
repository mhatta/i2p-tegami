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

import static i2p.tegami.crypto.Bytes.fromHex;
import static i2p.tegami.crypto.Bytes.toHex;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.security.SecureRandom;
import java.util.List;
import java.util.Map;

import org.bouncycastle.crypto.AsymmetricCipherKeyPair;
import org.bouncycastle.crypto.SecretWithEncapsulation;
import org.bouncycastle.pqc.crypto.xwing.XWingKEMExtractor;
import org.bouncycastle.pqc.crypto.xwing.XWingKEMGenerator;
import org.bouncycastle.pqc.crypto.xwing.XWingKeyGenerationParameters;
import org.bouncycastle.pqc.crypto.xwing.XWingKeyPairGenerator;
import org.bouncycastle.pqc.crypto.xwing.XWingPrivateKeyParameters;
import org.bouncycastle.pqc.crypto.xwing.XWingPublicKeyParameters;
import org.junit.jupiter.api.Test;

class XWingTest {
    private static final SecureRandom RANDOM = new SecureRandom();

    /** M0 completion criterion: agreement with the draft-10 test vectors. */
    @Test
    void matchesDraft10TestVectors() throws Exception {
        List<Map<String, String>> vectors = TestJson.readArray("/xwing/draft-10-test-vectors.json");
        assertEquals(3, vectors.size(), "draft-10 publishes three vectors");
        for (Map<String, String> v : vectors) {
            byte[] seed = fromHex(v.get("seed"));
            assertEquals(v.get("seed"), v.get("sk"), "sk is the seed");

            XWing.KeyPair kp = XWing.deriveKeyPair(seed);
            assertEquals(v.get("pk"), toHex(kp.publicKey()), "pk");
            assertArrayEquals(seed, kp.seed());

            XWing.Encapsulation enc = XWing.encapsulateDerand(fromHex(v.get("pk")), fromHex(v.get("eseed")));
            assertEquals(v.get("ct"), toHex(enc.ciphertext()), "ct");
            assertEquals(v.get("ss"), toHex(enc.sharedSecret()), "ss from encapsulation");

            assertEquals(v.get("ss"), toHex(XWing.decapsulate(fromHex(v.get("ct")), seed)), "ss from decapsulation");
        }
    }

    @Test
    void sizes() {
        XWing.KeyPair kp = XWing.generateKeyPair(RANDOM);
        XWing.Encapsulation enc = XWing.encapsulate(kp.publicKey(), RANDOM);
        assertEquals(32, kp.seed().length);
        assertEquals(1216, kp.publicKey().length);
        assertEquals(1120, enc.ciphertext().length);
        assertEquals(32, enc.sharedSecret().length);
    }

    @Test
    void randomRoundTrip() {
        for (int i = 0; i < 20; i++) {
            XWing.KeyPair kp = XWing.generateKeyPair(RANDOM);
            XWing.Encapsulation enc = XWing.encapsulate(kp.publicKey(), RANDOM);
            assertArrayEquals(enc.sharedSecret(), XWing.decapsulate(enc.ciphertext(), kp.seed()));
        }
    }

    @Test
    void wrongKeyGivesDifferentSecret() {
        XWing.KeyPair a = XWing.generateKeyPair(RANDOM);
        XWing.KeyPair b = XWing.generateKeyPair(RANDOM);
        XWing.Encapsulation enc = XWing.encapsulate(a.publicKey(), RANDOM);
        assertFalse(java.util.Arrays.equals(enc.sharedSecret(), XWing.decapsulate(enc.ciphertext(), b.seed())));
    }

    @Test
    void modifiedCiphertextGivesDifferentSecret() {
        XWing.KeyPair kp = XWing.generateKeyPair(RANDOM);
        XWing.Encapsulation enc = XWing.encapsulate(kp.publicKey(), RANDOM);
        for (int pos : new int[] {0, 1087, 1088, 1119}) { // first/last byte of ct_M and of ct_X
            byte[] ct = enc.ciphertext();
            ct[pos] ^= 1;
            assertFalse(java.util.Arrays.equals(enc.sharedSecret(), XWing.decapsulate(ct, kp.seed())), "pos " + pos);
        }
    }

    @Test
    void rejectsWrongLengths() {
        byte[] pk = XWing.generateKeyPair(RANDOM).publicKey();
        assertThrows(IllegalArgumentException.class, () -> XWing.deriveKeyPair(new byte[31]));
        assertThrows(IllegalArgumentException.class, () -> XWing.encapsulate(new byte[1215], RANDOM));
        assertThrows(IllegalArgumentException.class, () -> XWing.encapsulateDerand(pk, new byte[63]));
        assertThrows(IllegalArgumentException.class, () -> XWing.decapsulate(new byte[1119], new byte[32]));
    }

    @Test
    void rejectsMlKemKeyFailingModulusCheck() {
        byte[] pk = XWing.generateKeyPair(RANDOM).publicKey();
        // Set the first 12-bit coefficient of t to 0xFFF >= q = 3329.
        pk[0] = (byte) 0xFF;
        pk[1] = (byte) (pk[1] | 0x0F);
        assertThrows(IllegalArgumentException.class, () -> XWing.encapsulate(pk, RANDOM));
    }

    @Test
    void destroyedKeyPairRefusesSeed() {
        XWing.KeyPair kp = XWing.generateKeyPair(RANDOM);
        kp.destroy();
        assertThrows(IllegalStateException.class, kp::seed);
    }

    /** Interoperability with BouncyCastle's own X-Wing (draft-07), in both directions. */
    @Test
    void interoperatesWithBouncyCastleXWing() {
        XWingKeyPairGenerator gen = new XWingKeyPairGenerator();
        gen.init(new XWingKeyGenerationParameters(RANDOM));
        AsymmetricCipherKeyPair bcKp = gen.generateKeyPair();
        XWingPrivateKeyParameters bcSk = (XWingPrivateKeyParameters) bcKp.getPrivate();
        XWingPublicKeyParameters bcPk = (XWingPublicKeyParameters) bcKp.getPublic();

        // Same seed, same public key.
        assertArrayEquals(bcPk.getEncoded(), XWing.publicKey(bcSk.getSeed()));

        // BouncyCastle encapsulates, we decapsulate.
        SecretWithEncapsulation bcEnc = new XWingKEMGenerator(RANDOM).generateEncapsulated(bcPk);
        assertArrayEquals(bcEnc.getSecret(), XWing.decapsulate(bcEnc.getEncapsulation(), bcSk.getSeed()));

        // We encapsulate, BouncyCastle decapsulates.
        XWing.Encapsulation enc = XWing.encapsulate(bcPk.getEncoded(), RANDOM);
        assertArrayEquals(enc.sharedSecret(), new XWingKEMExtractor(bcSk).extractSecret(enc.ciphertext()));
    }
}
