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

class SymSealTest {
    private static final SecureRandom RANDOM = new SecureRandom();

    @Test
    void roundTripAndBinding() throws Exception {
        byte[] k = new byte[32];
        RANDOM.nextBytes(k);
        byte[] aad = Bytes.utf8("hop");
        byte[] pt = new byte[1584];
        RANDOM.nextBytes(pt);
        byte[] c = SymSeal.seal(k, Labels.RET_LAYER, aad, pt);
        assertEquals(pt.length + 16, c.length);
        assertArrayEquals(pt, SymSeal.open(k, Labels.RET_LAYER, aad, c));

        assertThrows(DecryptionException.class, () -> SymSeal.open(k, Labels.RET, aad, c));
        assertThrows(DecryptionException.class, () -> SymSeal.open(k, Labels.RET_LAYER, new byte[0], c));
        byte[] k2 = k.clone();
        k2[0] ^= 1;
        assertThrows(DecryptionException.class, () -> SymSeal.open(k2, Labels.RET_LAYER, aad, c));
        byte[] bad = c.clone();
        bad[5] ^= 1;
        assertThrows(DecryptionException.class, () -> SymSeal.open(k, Labels.RET_LAYER, aad, bad));
    }

    @Test
    void matchesSpecConstruction() {
        byte[] k = new byte[32];
        RANDOM.nextBytes(k);
        byte[] key = Hkdf.sha256(k, new byte[0], Bytes.ascii(Labels.RET_LAYER), 32);
        byte[] expected = Aead.encrypt(key, new byte[12], new byte[0], Bytes.utf8("x"));
        assertArrayEquals(expected, SymSeal.seal(k, Labels.RET_LAYER, new byte[0], Bytes.utf8("x")));
    }

    @Test
    void rejectsWrongKeySize() {
        assertThrows(IllegalArgumentException.class, () -> SymSeal.seal(new byte[16], Labels.RET_LAYER, new byte[0],
                new byte[0]));
    }
}
