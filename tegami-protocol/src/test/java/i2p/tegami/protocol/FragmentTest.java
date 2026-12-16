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

package i2p.tegami.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import i2p.tegami.protocol.data.Fragment;
import i2p.tegami.protocol.data.MailHeader;

class FragmentTest {
    private static final Fixtures F = new Fixtures();
    private static final ProtocolParams P = Fixtures.P;
    private static final int SIZE = P.fragmentSize();

    private static Fragment parse(byte[] u) throws MalformedPacketException {
        return Fragment.decode(u, P);
    }

    @Test
    void roundTripFillsTheFragment() throws Exception {
        Bytes32 msid = Bytes32.random(F.random);
        byte[] big = new byte[Fragment.capacity(SIZE, null)];
        F.random.nextBytes(big);
        Fragment f = F.fragment(msid, 3, 4, big);
        byte[] u = f.encode(SIZE);
        assertEquals(SIZE, u.length);
        Fragment g = parse(u);
        assertArrayEquals(big, g.message());
        assertEquals(3, g.frid());
        assertEquals(4, g.nfr());
        assertThrows(IllegalArgumentException.class, () -> F.fragment(msid, 1, 2, new byte[big.length + 1]).encode(SIZE));
    }

    @Test
    void padContentIsNotChecked() throws Exception {
        byte[] u = F.fragment(Bytes32.random(F.random), 1, 2, new byte[5]).encode(SIZE);
        u[SIZE - 1] = 0x55;
        parse(u);
    }

    @Test
    void structuralRules() {
        byte[] u = F.fragment(Bytes32.random(F.random), 1, 2, new byte[5]).encode(SIZE);
        // FRID offset 66, NFR 68, HLEN 70, CALG 72, MLEN 73
        assertThrows(MalformedPacketException.class, () -> parse(set16(u, 68, 0)));           // NFR = 0
        assertThrows(MalformedPacketException.class, () -> parse(set16(u, 68, 3001)));        // NFR > MAX_FRAGMENTS
        assertThrows(MalformedPacketException.class, () -> parse(set16(u, 66, 2)));           // FRID >= NFR
        assertThrows(MalformedPacketException.class, () -> parse(set16(u, 66, 0)));           // fragment 0 without HDR
        byte[] calg = u.clone();
        calg[72] = 2;
        assertThrows(MalformedPacketException.class, () -> parse(calg));
        byte[] mlen = u.clone();
        mlen[73] = 0x7F;                                                                     // MLEN beyond the end
        assertThrows(MalformedPacketException.class, () -> parse(mlen));
        byte[] type = u.clone();
        type[0] = 'E';
        assertThrows(MalformedPacketException.class, () -> parse(type));
    }

    @Test
    void headerRules() throws Exception {
        Bytes32 msid = Bytes32.random(F.random);
        Fragment f0 = F.fragment0(msid, 2, new byte[10]);
        byte[] u = f0.encode(SIZE);
        Fragment g = parse(u);
        g.header().verifySignature(msid, 2);
        // The signature covers MSID and NFR.
        assertThrows(InvalidPacketException.class, () -> g.header().verifySignature(Bytes32.random(F.random), 2));
        assertThrows(InvalidPacketException.class, () -> g.header().verifySignature(msid, 3));
        // FLAGS at 72: unknown bits, PAIR without SIGNED
        byte[] unknown = u.clone();
        unknown[72] |= 0x04;
        assertThrows(MalformedPacketException.class, () -> parse(unknown));
        // PAIR without SIGNED: parsed, but the secret is not trusted (spec 9.1: ignored)
        Bytes32 p = Bytes32.random(F.random);
        ByteWriter hdr = new ByteWriter().u8(MailHeader.FLAG_PAIR).bytes32(p).u32(0).bytes32(p).bytes32(p).u32(7);
        byte[] hb = hdr.toByteArray();
        byte[] unsignedPair = new ByteWriter().u8('U').u8(1).bytes32(msid).bytes32(p).u16(0).u16(1).var16(hb)
                .u8(0).var32(new byte[0]).zeros(100).toByteArray();
        MailHeader up = parse(unsignedPair).header();
        assertEquals(true, up.isPair());
        assertEquals(p, up.pairSecret());
        assertNull(up.trustedPairSecret());
        assertEquals(g.header().pairSecret(), g.header().trustedPairSecret());
        // HLEN that does not match FLAGS
        assertThrows(MalformedPacketException.class, () -> parse(set16(u, 70, MailHeader.MAX_SIZE - 1)));
        // a header in fragment 1
        assertThrows(MalformedPacketException.class, () -> parse(set16(u, 66, 1)));
        // tampered RCPT fails the signature
        byte[] rcpt = u.clone();
        rcpt[73] ^= 1;
        Fragment t = parse(rcpt);
        assertThrows(InvalidPacketException.class, () -> t.header().verifySignature(msid, 2));
    }

    @Test
    void constructorEnforcesTheSameRules() {
        Bytes32 m = Bytes32.random(F.random);
        MailHeader h = MailHeader.anonymous(m, 0, m);
        assertThrows(IllegalArgumentException.class, () -> new Fragment(m, m, 0, 1, null, 0, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new Fragment(m, m, 1, 2, h, 0, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new Fragment(m, m, 2, 2, null, 0, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new Fragment(m, m, 0, 1, h, 7, new byte[0]));
    }

    private static byte[] set16(byte[] src, int off, int v) {
        byte[] b = src.clone();
        b[off] = (byte) (v >>> 8);
        b[off + 1] = (byte) v;
        return b;
    }
}
