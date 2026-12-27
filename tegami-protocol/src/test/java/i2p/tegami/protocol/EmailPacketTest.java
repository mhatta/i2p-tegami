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
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.DecryptionException;
import i2p.tegami.crypto.Hashes;
import i2p.tegami.crypto.Labels;
import i2p.tegami.crypto.Seal;
import i2p.tegami.crypto.XWing;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.Fragment;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.MailHeader;

class EmailPacketTest {
    private static final Fixtures F = new Fixtures();
    private static final ProtocolParams P = Fixtures.P;
    private static final byte[] MSG = "Subject: test\r\n\r\nbody".getBytes(StandardCharsets.US_ASCII);

    @Test
    void sizesFollowTheSpec() {
        assertEquals(6960, P.fragmentSize());
        Fragment f0 = F.fragment0(Bytes32.random(F.random), 1, MSG);
        EmailPacket e = F.email(f0);
        assertEquals(8192, e.encode().length);
        assertEquals(0, e.time());
        assertEquals(5494, MailHeader.MAX_SIZE);
        assertEquals(6960 - 77 - 5494, Fragment.capacity(P.fragmentSize(), f0.header()));
    }

    @Test
    void sealOpenAndChecks() throws Exception {
        Bytes32 msid = Bytes32.random(F.random);
        Fragment f0 = F.fragment0(msid, 1, MSG);
        EmailPacket e = F.email(f0);
        e.verifyKey();
        assertArrayEquals(Hashes.h(Labels.EMAIL_KEY, e.dv().bytes(), e.rand(), e.sealed()), e.key().bytes());
        assertArrayEquals(Hashes.h(Labels.DV, f0.da().bytes()), e.dv().bytes());

        Fragment g = EmailPacket.decode(e.encode(), P).open(F.bobKem.seed(), P);
        assertEquals(msid, g.msid());
        assertEquals(f0.da(), g.da());
        assertArrayEquals(MSG, g.message());
        MailHeader h = g.header();
        assertTrue(h.isSigned());
        assertTrue(h.isPair());
        h.verifySignature(msid, 1);
        assertEquals(Address.of(F.alice.publicKey(), F.aliceRh), h.senderAddress());
        assertEquals(F.bobAh(), h.recipient());
        assertEquals(MailHeader.messageHash(Fragment.CALG_NONE, MSG), h.messageHash());
    }

    /** Whoever gets a signed mail cannot make it one from another address of the same signing key. */
    @Test
    void theReserveKeyIsSigned() throws Exception {
        Bytes32 msid = Bytes32.random(F.random);
        byte[] u = F.fragment0(msid, 1, MSG).encode(P.fragmentSize());
        int at = 72 + MailHeader.BASE_SIZE + MailHeader.PAIR_SIZE + 1984; // SRH
        assertArrayEquals(F.aliceRh, java.util.Arrays.copyOfRange(u, at, at + 32));
        u[at] ^= 1;
        MailHeader h = Fragment.decode(u, P).header();
        assertThrows(InvalidPacketException.class, () -> h.verifySignature(msid, 1));
    }

    @Test
    void storageCheckCatchesAnyChangeExceptTime() throws Exception {
        EmailPacket e = F.email(F.fragment(Bytes32.random(F.random), 1, 2, new byte[100]));
        byte[] enc = e.encode();
        // KEY, DV, RAND, SEALED (start, middle, end)
        for (int off : new int[] {2, 42, 74, 96, 1000, 8191}) {
            byte[] bad = enc.clone();
            bad[off] ^= 1;
            assertThrows(InvalidPacketException.class, () -> EmailPacket.decode(bad, P).verifyKey(), "offset " + off);
        }
        // TIME (offset 34..41) is set by storage nodes and is not covered by KEY.
        assertDoesNotThrow(() -> EmailPacket.decode(e.withTime(123).encode(), P).verifyKey());
    }

    @Test
    void wrongKeyOrSwappedDvCannotOpen() throws Exception {
        EmailPacket e = F.email(F.fragment(Bytes32.random(F.random), 1, 2, new byte[10]));
        assertThrows(DecryptionException.class, () -> e.open(XWing.generateKeyPair(F.random).seed(), P));
        // Replace DV (and recompute KEY so the storage check passes): the AEAD tag fails.
        byte[] enc = e.encode();
        Bytes32 otherDv = Bytes32.random(F.random);
        otherDv.copyTo(enc, 42);
        EmailPacket.keyOf(otherDv, e.rand(), e.sealed()).copyTo(enc, 2);
        EmailPacket swapped = EmailPacket.decode(enc, P);
        swapped.verifyKey();
        assertThrows(DecryptionException.class, () -> swapped.open(F.bobKem.seed(), P));
    }

    /** Nothing in the packet but the ciphertext depends on whom it is for (audit of December 2026). */
    @Test
    void doesNotSayWhomItIsFor() {
        Bytes32 msid = Bytes32.random(F.random);
        EmailPacket a = F.email(F.fragment(msid, 1, 2, new byte[10]));
        EmailPacket b = F.email(F.fragment(msid, 1, 2, new byte[10]));
        assertFalse(java.util.Arrays.equals(a.rand(), b.rand()));
        assertFalse(java.util.Arrays.equals(KeyBundle.kemIdOf(F.bobKem.publicKey()), a.rand()));
    }

    /** A sender who seals with a DV that is not H(DA) is caught when opening. */
    @Test
    void dvMustMatchDa() throws Exception {
        Fragment f = F.fragment(Bytes32.random(F.random), 1, 2, new byte[10]);
        Bytes32 wrongDv = Bytes32.random(F.random);
        byte[] rand = new byte[EmailPacket.RAND_SIZE];
        byte[] aad = Bytes.concat(new byte[] {'E', 1}, wrongDv.bytes(), rand);
        byte[] sealed = Seal.seal(F.bobKem.publicKey(), Labels.MAIL, aad, f.encode(P.fragmentSize()), F.random);
        byte[] enc = new ByteWriter().u8('E').u8(1).bytes32(EmailPacket.keyOf(wrongDv, rand, sealed)).u64(0)
                .bytes32(wrongDv).bytes(rand).bytes(ProofOfWork.NONE.encode()).var32(sealed).toByteArray();
        EmailPacket e = EmailPacket.decode(enc, P);
        e.verifyKey();
        assertThrows(InvalidPacketException.class, () -> e.open(F.bobKem.seed(), P));
    }

    /** The work is for one KEY, is not covered by it, and is no proof for an Index entry. */
    @Test
    void carriesItsOwnWork() throws Exception {
        EmailPacket e = F.email(F.fragment(Bytes32.random(F.random), 1, 2, new byte[10]));
        assertEquals(ProofOfWork.NONE, e.pow());
        EmailPacket w = EmailPacket.decode(e.withWork(10).encode(), P);
        assertEquals(e.key(), w.key());
        w.verifyKey();
        assertEquals(10, w.pow().difficulty());
        assertTrue(w.pow().verifyEmail(w.key()));
        assertEquals(w.pow(), w.withTime(5).pow());
        assertEquals(0, ProofOfWork.emailHash(w.key(), 10, w.pow().nonce())[0]);
        Bytes32 other = Bytes32.random(F.random);
        ProofOfWork hard = ProofOfWork.computeEmail(w.key(), 16);
        assertFalse(hard.verifyEmail(other));
        assertFalse(hard.verify(Bytes32.ZERO, w.key()));
        w.open(F.bobKem.seed(), P);
    }

    @Test
    void lengthMustBeEmailSize() {
        byte[] enc = F.email(F.fragment(Bytes32.random(F.random), 1, 2, new byte[1])).encode();
        assertThrows(MalformedPacketException.class, () -> EmailPacket.decode(java.util.Arrays.copyOf(enc, 8191), P));
        ProtocolParams small = new ProtocolParams(4096, 3000, 16, 4, 0);
        assertThrows(MalformedPacketException.class, () -> EmailPacket.decode(enc, small));
        byte[] badSlen = enc.clone();
        badSlen[95] ^= 1;
        assertThrows(MalformedPacketException.class, () -> EmailPacket.decode(badSlen, P));
    }

    @Test
    void anonymousMailHasNoSender() throws Exception {
        Bytes32 msid = Bytes32.random(F.random);
        MailHeader h = MailHeader.anonymous(F.bobAh(), MSG.length, MailHeader.messageHash(0, MSG));
        Fragment f = new Fragment(msid, Bytes32.random(F.random), 0, 1, h, 0, MSG);
        Fragment g = F.email(f).open(F.bobKem.seed(), P);
        assertNull(g.header().senderAddress());
        assertEquals(MailHeader.BASE_SIZE, g.header().size());
        g.header().verifySignature(msid, 1); // no-op for anonymous mail
    }
}
