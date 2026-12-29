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
import java.util.Locale;

import org.junit.jupiter.api.Test;

class ReserveCopyTest {
    private static final SecureRandom R = new SecureRandom();

    /** The copy alone gives the address, and a key that signs for it. */
    @Test
    void theCopyGivesTheAddress() throws Exception {
        CompositeSignature.PrivateKey k = CompositeSignature.generate(R);
        ReserveKey r = ReserveKey.generate(R);
        String s = new ReserveCopy(r.seed(), Address.keyHash(k.publicKey())).toString();
        assertEquals(116, s.length());
        assertTrue(s.startsWith("tgk1"));
        ReserveCopy c = ReserveCopy.parse(s);
        assertEquals(Address.of(k.publicKey(), r.hash()), c.address());
        byte[] sig = c.key().sign(new byte[] {1}, R);
        assertTrue(ReserveKey.verify(r.publicKey(), new byte[] {1}, sig));
        assertFalse(ReserveKey.verify(r.publicKey(), new byte[] {2}, sig));
        assertFalse(ReserveKey.verify(r.publicKey(), new byte[] {1}, new byte[3]));
    }

    @Test
    void howItIsTyped() throws Exception {
        ReserveCopy c = new ReserveCopy(new byte[32], new byte[32]);
        String g = c.grouped();
        assertEquals(29, g.split(" ").length);
        assertEquals(c.toString(), ReserveCopy.parse(" " + g.toUpperCase(Locale.ROOT).replace(" ", "\n") + " ").toString());
        assertEquals(c.toString(), ReserveCopy.parse(g.replace(' ', '-')).toString());
        String s = c.toString();
        for (int i = 4; i < s.length(); i++) {
            String bad = s.substring(0, i) + (s.charAt(i) == 'b' ? 'c' : 'b') + s.substring(i + 1);
            assertThrows(InvalidAddressException.class, () -> ReserveCopy.parse(bad));
        }
        assertThrows(InvalidAddressException.class, () -> ReserveCopy.parse(s.substring(1)));
        assertThrows(InvalidAddressException.class, () -> ReserveCopy.parse(s + "a"));
        assertThrows(InvalidAddressException.class, () -> ReserveCopy.parse(s.substring(0, 115) + "é"));
        assertThrows(ReserveCopyException.class, () -> Address.parse(s));
        assertThrows(ReserveCopyException.class, () -> Address.parseMailAddress(s));
    }

    @Test
    void withoutTheSeedThereIsOnlyTheHash() {
        ReserveKey r = ReserveKey.generate(R);
        ReserveKey p = ReserveKey.publicOnly(r.publicKey());
        assertTrue(r.hasSeed());
        assertFalse(p.hasSeed());
        assertArrayEquals(r.hash(), p.hash());
        assertThrows(IllegalStateException.class, p::seed);
        assertThrows(IllegalStateException.class, () -> p.sign(new byte[1], R));
        p.destroy();
    }
}
