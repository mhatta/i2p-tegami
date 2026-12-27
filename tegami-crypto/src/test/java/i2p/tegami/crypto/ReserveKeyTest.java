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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.SecureRandom;

import org.bouncycastle.crypto.params.SLHDSAParameters;
import org.bouncycastle.crypto.params.SLHDSAPublicKeyParameters;
import org.bouncycastle.crypto.signers.SLHDSASigner;
import org.junit.jupiter.api.Test;

class ReserveKeyTest {
    private static final SecureRandom R = new SecureRandom();

    @Test
    void theSeedGivesTheKey() {
        ReserveKey k = ReserveKey.generate(R);
        ReserveKey again = ReserveKey.fromSeed(k.seed());
        assertEquals(ReserveKey.PUBLIC_KEY_SIZE, k.publicKey().length);
        assertArrayEquals(k.publicKey(), again.publicKey());
        assertArrayEquals(k.hash(), again.hash());
        assertArrayEquals(k.hash(), ReserveKey.of(k.seed(), k.publicKey()).hash());
        assertFalse(java.util.Arrays.equals(k.publicKey(), ReserveKey.generate(R).publicKey()));
    }

    /** What the key is kept for must work: a signature with it. */
    @Test
    void itCanSign() throws Exception {
        ReserveKey k = ReserveKey.generate(R);
        byte[] m = {1, 2, 3};
        SLHDSASigner s = new SLHDSASigner();
        s.init(true, ReserveKey.privateKey(k.seed()));
        byte[] sig = s.generateSignature(m);
        assertEquals(16_224, sig.length);
        s.init(false, new SLHDSAPublicKeyParameters(SLHDSAParameters.sha2_192s, k.publicKey()));
        assertTrue(s.verifySignature(m, sig));
    }

    @Test
    void destroyedIsGone() {
        ReserveKey k = ReserveKey.generate(R);
        k.destroy();
        assertTrue(k.isDestroyed());
        assertThrows(IllegalStateException.class, k::seed);
    }
}
