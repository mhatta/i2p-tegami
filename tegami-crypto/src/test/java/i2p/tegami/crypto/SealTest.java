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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.security.SecureRandom;

import org.junit.jupiter.api.Test;

class SealTest {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final byte[] AAD = Bytes.utf8("aad");

    @Test
    void roundTripAndLength() throws Exception {
        XWing.KeyPair kp = XWing.generateKeyPair(RANDOM);
        for (int len : new int[] {0, 1, 100, 8192}) {
            byte[] pt = new byte[len];
            RANDOM.nextBytes(pt);
            byte[] sealed = Seal.seal(kp.publicKey(), Labels.MAIL, AAD, pt, RANDOM);
            assertEquals(1120 + len + 16, sealed.length);
            assertArrayEquals(pt, Seal.open(kp.seed(), Labels.MAIL, AAD, sealed));
        }
    }

    @Test
    void bindsLabelAadKeyAndContents() {
        XWing.KeyPair kp = XWing.generateKeyPair(RANDOM);
        byte[] sealed = Seal.seal(kp.publicKey(), Labels.MAIL, AAD, Bytes.utf8("hello"), RANDOM);

        assertThrows(DecryptionException.class, () -> Seal.open(kp.seed(), Labels.RELAY, AAD, sealed));
        assertThrows(DecryptionException.class, () -> Seal.open(kp.seed(), Labels.MAIL, Bytes.utf8("aaD"), sealed));
        assertThrows(DecryptionException.class,
                () -> Seal.open(XWing.generateKeyPair(RANDOM).seed(), Labels.MAIL, AAD, sealed));
        for (int pos : new int[] {0, 1119, 1120, sealed.length - 1}) {
            byte[] bad = sealed.clone();
            bad[pos] ^= 1;
            assertThrows(DecryptionException.class, () -> Seal.open(kp.seed(), Labels.MAIL, AAD, bad), "pos " + pos);
        }
        assertThrows(DecryptionException.class,
                () -> Seal.open(kp.seed(), Labels.MAIL, AAD, Bytes.slice(sealed, 0, Seal.OVERHEAD - 1)));
    }

    /** The construction is exactly the one written in spec 5.4. */
    @Test
    void matchesSpecConstruction() throws Exception {
        XWing.KeyPair kp = XWing.generateKeyPair(RANDOM);
        byte[] eseed = new byte[64];
        RANDOM.nextBytes(eseed);
        byte[] pt = Bytes.utf8("plaintext");
        byte[] sealed = Seal.sealDerand(kp.publicKey(), Labels.MAIL, AAD, pt, eseed);

        XWing.Encapsulation enc = XWing.encapsulateDerand(kp.publicKey(), eseed);
        byte[] key = Hkdf.sha256(enc.sharedSecret(), Hashes.sha256(enc.ciphertext()), Bytes.ascii(Labels.MAIL), 32);
        byte[] expected = Bytes.concat(enc.ciphertext(), Aead.encrypt(key, new byte[12], AAD, pt));
        assertArrayEquals(expected, sealed);
    }
}
