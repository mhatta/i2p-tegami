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

package i2p.tegami.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.data.Fragment;

/** Spec 7.2: fragments, compression and the checks on assembly. */
class MessageCodecTest {
    static final SecureRandom R = new SecureRandom();
    static final ProtocolParams P = ProtocolParams.DEFAULT;
    final Bytes32 me = Bytes32.random(R);
    final CompositeSignature.PrivateKey alice = CompositeSignature.generate(R);

    static byte[] random(int n) {
        byte[] b = new byte[n];
        R.nextBytes(b);
        return b;
    }

    List<Fragment> encode(byte[] msg, CompositeSignature.PrivateKey signer, Bytes32 pair) throws Exception {
        return MessageCodec.encode(msg, Bytes32.random(R), me, signer, signer == null ? null : new byte[32], pair, 12345, P, P.maxFragments(), R);
    }

    @Test
    void smallSignedMailIsOneFragment() throws Exception {
        byte[] msg = "Subject: hi\r\n\r\nhello".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        List<Fragment> fs = encode(msg, alice, Bytes32.random(R));
        assertEquals(1, fs.size());
        MessageCodec.Assembled a = MessageCodec.assemble(fs, me);
        assertArrayEquals(msg, a.message());
        assertTrue(a.header().isSigned() && a.header().isPair());
        assertEquals(12345, a.header().pairFrom());
        for (Fragment f : fs) {
            assertEquals(P.fragmentSize(), f.encode(P.fragmentSize()).length, "padded to the fixed size");
        }
    }

    @Test
    void largeMailIsSplitAndReassembledInAnyOrder() throws Exception {
        byte[] msg = random(100_000); // does not compress
        List<Fragment> fs = new ArrayList<>(encode(msg, null, null));
        int first = P.fragmentSize() - Fragment.FIXED_SIZE - i2p.tegami.protocol.data.MailHeader.BASE_SIZE;
        int rest = P.fragmentSize() - Fragment.FIXED_SIZE;
        assertEquals(1 + (100_000 - first + rest - 1) / rest, fs.size());
        assertEquals(Fragment.CALG_NONE, fs.get(0).calg());
        Collections.shuffle(fs, R);
        assertArrayEquals(msg, MessageCodec.assemble(fs, me).message());
    }

    @Test
    void textIsCompressed() throws Exception {
        byte[] msg = "Subject: x\r\n\r\n".concat("all work and no play ".repeat(5000))
                .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        List<Fragment> fs = encode(msg, alice, null);
        assertEquals(Fragment.CALG_DEFLATE, fs.get(0).calg());
        assertEquals(1, fs.size(), "105 KB of repeated text fits in one fragment");
        assertArrayEquals(msg, MessageCodec.assemble(fs, me).message());
    }

    @Test
    void tooManyFragmentsForTheMailbox() {
        MailException e = assertThrows(MailException.class, () -> MessageCodec.encode(random(200_000),
                Bytes32.random(R), me, null, null, null, 0, P, P.pubMaxFragments(), R));
        assertTrue(e.getMessage().contains("at most 16"), e.getMessage());
    }

    @Test
    void assemblyChecks() throws Exception {
        List<Fragment> fs = encode(random(20_000), alice, null);
        assertThrows(MailException.class, () -> MessageCodec.assemble(fs.subList(1, fs.size()), me),
                "fragment 0 missing");
        assertThrows(MailException.class, () -> MessageCodec.assemble(fs, Bytes32.random(R)),
                "someone else's mail");
        List<Fragment> swapped = new ArrayList<>(fs);
        Fragment f1 = fs.get(1);
        byte[] m = f1.message();
        m[0] ^= 1;
        swapped.set(1, new Fragment(f1.msid(), f1.da(), f1.frid(), f1.nfr(), null, f1.calg(), m));
        assertThrows(MailException.class, () -> MessageCodec.assemble(swapped, me), "MHASH");
        List<Fragment> mixed = new ArrayList<>(fs);
        mixed.set(1, encode(random(20_000), alice, null).get(1));
        assertThrows(MailException.class, () -> MessageCodec.assemble(mixed, me), "another message");
    }

    @Test
    void compressionBombIsStopped() {
        byte[] zeros = new byte[MessageCodec.MAX_MESSAGE + 1];
        byte[] bomb = MessageCodec.deflate(zeros);
        assertTrue(bomb.length < 100_000);
        assertThrows(MailException.class, () -> MessageCodec.inflate(bomb));
        byte[] small = MessageCodec.deflate(new byte[MessageCodec.FREE_SIZE + 1]);
        assertThrows(MailException.class, () -> MessageCodec.inflate(small), "5 KB that would become 4 MB");
    }

    @Test
    void mailThatLooksLikeABombIsSentUncompressed() throws Exception {
        byte[] zeros = new byte[MessageCodec.FREE_SIZE + 1];
        List<Fragment> fs = encode(zeros, alice, null);
        assertEquals(Fragment.CALG_NONE, fs.get(0).calg());
        assertEquals(zeros.length, MessageCodec.assemble(fs, me).message().length);
    }
}
