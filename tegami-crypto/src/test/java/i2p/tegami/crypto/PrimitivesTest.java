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
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.security.SecureRandom;

import org.junit.jupiter.api.Test;

/** Published test vectors for the building blocks, and the byte helpers. */
class PrimitivesTest {

    /** RFC 4648 section 10, lower-cased and without padding. */
    @Test
    void base32Rfc4648() {
        String[][] v = {{"", ""}, {"f", "my"}, {"fo", "mzxq"}, {"foo", "mzxw6"}, {"foob", "mzxw6yq"},
            {"fooba", "mzxw6ytb"}, {"foobar", "mzxw6ytboi"}};
        for (String[] p : v) {
            assertEquals(p[1], Base32.encode(Bytes.ascii(p[0])));
            assertArrayEquals(Bytes.ascii(p[0]), Base32.decode(p[1]));
        }
    }

    @Test
    void base32IsStrict() {
        assertThrows(IllegalArgumentException.class, () -> Base32.decode("MZXW6"));   // upper case
        assertThrows(IllegalArgumentException.class, () -> Base32.decode("my======")); // padding
        assertThrows(IllegalArgumentException.class, () -> Base32.decode("m"));        // impossible length
        assertThrows(IllegalArgumentException.class, () -> Base32.decode("mz"));       // non-zero trailing bits
        assertThrows(IllegalArgumentException.class, () -> Base32.decode("m1"));       // not in alphabet
    }

    @Test
    void base32RandomRoundTrip() {
        SecureRandom r = new SecureRandom();
        for (int n = 0; n < 70; n++) {
            byte[] b = new byte[n];
            r.nextBytes(b);
            String s = Base32.encode(b);
            assertEquals(Base32.encodedLength(n), s.length());
            assertArrayEquals(b, Base32.decode(s));
        }
    }

    /** RFC 5869 appendix A, test cases 1 and 3 (SHA-256). */
    @Test
    void hkdfRfc5869() {
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
                toHex(Hkdf.sha256(fromHex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"),
                        fromHex("000102030405060708090a0b0c"), fromHex("f0f1f2f3f4f5f6f7f8f9"), 42)));
        assertEquals("8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8",
                toHex(Hkdf.sha256(fromHex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"), new byte[0], new byte[0],
                        42)));
    }

    /** RFC 8439 section 2.8.2. */
    @Test
    void chacha20Poly1305Rfc8439() throws Exception {
        byte[] key = fromHex("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f");
        byte[] nonce = fromHex("070000004041424344454647");
        byte[] aad = fromHex("50515253c0c1c2c3c4c5c6c7");
        byte[] pt = Bytes.ascii("Ladies and Gentlemen of the class of '99: If I could offer you only one tip for "
                + "the future, sunscreen would be it.");
        String expected = "d31a8d34648e60db7b86afbc53ef7ec2a4aded51296e08fea9e2b5a736ee62d63dbea45e8ca9671282fafb69da92728b"
                + "1a71de0a9e060b2905d6a5b67ecd3b3692ddbd7f2d778b8c9803aee328091b58fab324e4fad675945585808b4831d7bc3ff4"
                + "def08e4b7a9de576d26586cec64b6116" + "1ae10b594f09e26a7e902ecbd0600691";
        byte[] ct = Aead.encrypt(key, nonce, aad, pt);
        assertEquals(expected, toHex(ct));
        assertArrayEquals(pt, Aead.decrypt(key, nonce, aad, ct));
        ct[0] ^= 1;
        assertThrows(DecryptionException.class, () -> Aead.decrypt(key, nonce, aad, ct));
    }

    @Test
    void labelledHashIsSha256OfLabelThenData() {
        assertEquals(toHex(Hashes.sha256(Bytes.ascii("tegami/node/v1abc"))),
                toHex(Hashes.h(Labels.NODE, Bytes.ascii("abc"))));
        // FIPS 180-4 "abc"
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                toHex(Hashes.sha256(Bytes.ascii("abc"))));
    }

    @Test
    void integerEncodingsAreBigEndian() {
        assertArrayEquals(fromHex("ff"), Bytes.u8(255));
        assertArrayEquals(fromHex("0102"), Bytes.u16(0x0102));
        assertArrayEquals(fromHex("01020304"), Bytes.u32(0x01020304L));
        assertArrayEquals(fromHex("ffffffff"), Bytes.u32(0xFFFFFFFFL));
        assertArrayEquals(fromHex("0102030405060708"), Bytes.u64(0x0102030405060708L));
        assertEquals(0xFFFFFFFFL, Bytes.readU32(fromHex("ffffffff"), 0));
        assertThrows(IllegalArgumentException.class, () -> Bytes.u8(256));
        assertThrows(IllegalArgumentException.class, () -> Bytes.u16(-1));
        assertThrows(IllegalArgumentException.class, () -> Bytes.u32(1L << 32));
    }
}
