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

class AddressTest {
    private static final SecureRandom RANDOM = new SecureRandom();

    @Test
    void formatAndRoundTrip() throws Exception {
        CompositeSignature.PrivateKey sk = CompositeSignature.generate(RANDOM);
        byte[] rh = randomHash();
        Address a = Address.of(sk.publicKey(), rh);
        String s = a.toString();
        assertEquals(63, s.length());
        assertTrue(s.startsWith("tg1"));
        assertTrue(s.matches("tg1[a-z2-7]{60}"));
        assertEquals(a, Address.parse(s));
        assertEquals(s + "@tegami", a.toMailAddress());
        assertEquals(a, Address.parseMailAddress(a.toMailAddress()));
        assertEquals(a, Address.parseMailAddress(s.toUpperCase(Locale.ROOT) + "@TEGAMI"));
        assertTrue(a.matches(sk.publicKey(), rh));
        assertFalse(a.matches(CompositeSignature.generate(RANDOM).publicKey(), rh));
        assertFalse(a.matches(sk.publicKey(), randomHash()));
    }

    @Test
    void matchesSpecFormula() {
        CompositeSignature.PrivateKey sk = CompositeSignature.generate(RANDOM);
        ReserveKey reserve = ReserveKey.generate(RANDOM);
        byte[] kh = Hashes.sha256(Bytes.ascii("tegami/skey/v2"), new byte[] {1}, sk.publicKey().ed25519(),
                sk.publicKey().mldsa());
        byte[] rh = Hashes.sha256(Bytes.ascii("tegami/rkey/v2"), new byte[] {1}, reserve.publicKey());
        assertArrayEquals(rh, reserve.hash());
        byte[] ah = Hashes.sha256(Bytes.ascii("tegami/addr/v2"), kh, rh);
        byte[] chk = Bytes.slice(Hashes.sha256(Bytes.ascii("tegami/chk/v1"), new byte[] {2}, ah), 0, 4);
        String expected = "tg1" + Base32.encode(Bytes.concat(new byte[] {2}, ah, chk));
        assertEquals(expected, Address.of(sk.publicKey(), rh).toString());
        assertArrayEquals(ah, Address.of(sk.publicKey(), rh).hash());
    }

    @Test
    void normalisesCaseAndWhitespace() throws Exception {
        Address a = Address.fromHash(randomHash());
        assertEquals(a, Address.parse("  " + a.toString().toUpperCase(Locale.ROOT) + "\n"));
    }

    @Test
    void rejectsInvalidAddresses() {
        Address a = Address.fromHash(randomHash());
        String s = a.toString();

        // every single-character substitution in the payload is caught (by Base32 or by the checksum)
        for (int i = 3; i < s.length(); i++) {
            char c = s.charAt(i);
            char r = c == 'a' ? 'b' : 'a';
            String bad = s.substring(0, i) + r + s.substring(i + 1);
            assertThrows(InvalidAddressException.class, () -> Address.parse(bad), "position " + i);
        }
        assertThrows(InvalidAddressException.class, () -> Address.parse("tg2" + s.substring(3)));
        assertThrows(InvalidAddressException.class, () -> Address.parse(s.substring(0, 62)));
        assertThrows(InvalidAddressException.class, () -> Address.parse(s + "a"));
        assertThrows(InvalidAddressException.class, () -> Address.parse(s.substring(0, 62) + "1"));
        assertThrows(InvalidAddressException.class, () -> Address.parse(""));
        assertThrows(InvalidAddressException.class, () -> Address.parseMailAddress(s + "@example.com"));

        // version byte other than 0x02, with a checksum computed for that version
        byte[] ah = a.hash();
        byte[] chk = Bytes.slice(Hashes.h(Labels.CHK, new byte[] {3}, ah), 0, 4);
        String v3 = "tg1" + Base32.encode(Bytes.concat(new byte[] {3}, ah, chk));
        assertThrows(InvalidAddressException.class, () -> Address.parse(v3));
        assertThrows(InvalidAddressException.class, () -> Address.parseAny(v3));
    }

    /** Addresses of 0.3.0 can still be read, but are told apart. */
    @Test
    void oldAddresses() throws Exception {
        CompositeSignature.PublicKey pk = CompositeSignature.generate(RANDOM).publicKey();
        byte[] ah = Hashes.sha256(Bytes.ascii("tegami/addr/v1"), pk.ed25519(), pk.mldsa());
        byte[] chk = Bytes.slice(Hashes.sha256(Bytes.ascii("tegami/chk/v1"), new byte[] {1}, ah), 0, 4);
        String old = "tg1" + Base32.encode(Bytes.concat(new byte[] {1}, ah, chk));
        assertEquals(old, Address.oldOf(pk).toString());
        assertThrows(OldAddressException.class, () -> Address.parse(old));
        assertThrows(OldAddressException.class, () -> Address.parseMailAddress(old + "@tegami"));
        Address a = Address.parseAny(old);
        assertTrue(a.isOld());
        assertEquals(old, a.toString());
        assertEquals(Address.oldOf(pk), a);
        assertFalse(a.equals(Address.fromHash(ah)), "the same hash, but another version");
        assertFalse(Address.fromHash(ah).isOld());
    }

    private static byte[] randomHash() {
        byte[] h = new byte[32];
        RANDOM.nextBytes(h);
        return h;
    }
}
