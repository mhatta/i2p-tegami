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

import static i2p.tegami.protocol.Fixtures.NOW;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.protocol.comm.CommPacket;
import i2p.tegami.protocol.comm.CommPackets;
import i2p.tegami.protocol.comm.RetrieveRequest;
import i2p.tegami.protocol.data.DataPackets;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.MailHeader;
import i2p.tegami.protocol.data.Succession;
import i2p.tegami.protocol.data.SuccessionPart;

/** The certificate for a replaced signing key (spec 3.4), and the key bundles and mail that refer to it. */
class SuccessionTest {
    private static final Fixtures F = new Fixtures();
    private static final Address BOB = Address.of(F.bob.publicKey(), F.bobReserve.hash());
    private static final Bytes32 AH = Bytes32.of(BOB.hash());

    @Test
    void theAddressStays() throws Exception {
        Succession s = Succession.decode(F.succession.encode());
        assertEquals(18_299, s.encode().length);
        assertEquals(BOB, s.address());
        s.verifyFor(AH);
        assertEquals(F.bob2.publicKey(), s.signingKey());
        assertEquals(F.succession.hash(), s.hash());
        assertThrows(InvalidPacketException.class, () -> s.verifyFor(F.bobAh()));
    }

    @Test
    void everyByteIsSigned() throws Exception {
        byte[] enc = F.succession.encode();
        for (int i : new int[] {1, 40, 90, 95, 200, 2000, 2075, 10_000, enc.length - 1}) {
            byte[] bad = enc.clone();
            bad[i] ^= 1;
            Succession s;
            try {
                s = Succession.decode(bad);
            } catch (MalformedPacketException e) {
                continue;
            }
            assertThrows(InvalidPacketException.class, () -> s.verifyFor(AH), "byte " + i);
            assertNotEquals(F.succession.hash(), s.hash());
        }
        // somebody else's reserve key makes one for their own address only
        Succession other = Succession.create(Address.keyHash(F.bob.publicKey()),
                i2p.tegami.crypto.ReserveKey.generate(F.random), F.alice.publicKey(), NOW, F.random);
        assertThrows(InvalidPacketException.class, () -> other.verifyFor(AH));
    }

    @Test
    void partsAreCheckedOneByOne() throws Exception {
        List<SuccessionPart> parts = new ArrayList<>();
        ProofOfWork work = ProofOfWork.computeBundle(KeyBundle.bkey(BOB.hash()), NOW, 8);
        for (SuccessionPart p : F.succession.parts()) {
            byte[] enc = p.withWork(work).encode();
            assertTrue(enc.length < 6300, "fits a datagram through relays: " + enc.length);
            SuccessionPart q = (SuccessionPart) DataPackets.decode(enc, Fixtures.P);
            assertEquals(F.succession.hash(), q.hash());
            assertEquals(KeyBundle.bkey(BOB.hash()), q.bkey());
            assertTrue(q.work().verifyBundle(q.bkey(), q.since()));
            byte[] bad = enc.clone();
            bad[enc.length - 1] ^= 1;
            assertThrows(MalformedPacketException.class, () -> SuccessionPart.decode(bad));
            parts.add(q);
        }
        Succession.join(parts).verifyFor(AH);
        assertThrows(MalformedPacketException.class, () -> Succession.join(parts.subList(0, 2)));
        assertThrows(MalformedPacketException.class,
                () -> Succession.join(List.of(parts.get(1), parts.get(0), parts.get(2))));
        Succession later = Succession.create(Address.keyHash(F.bob.publicKey()), F.bobReserve, F.bob2.publicKey(),
                NOW + 1, F.random);
        assertThrows(MalformedPacketException.class,
                () -> Succession.join(List.of(parts.get(0), parts.get(1), later.parts().get(2))));
    }

    @Test
    void aRequestNamesThePart() throws Exception {
        Bytes32 cid = Bytes32.random(F.random);
        RetrieveRequest q = RetrieveRequest.succession(cid, KeyBundle.bkey(BOB.hash()), F.succession.hash(), 2);
        CommPacket back = CommPackets.decode(q.encode(), Fixtures.P);
        assertEquals(q, back);
        byte[] bad = q.encode();
        bad[bad.length - 1 - 8 - 32] = 3;
        assertThrows(MalformedPacketException.class, () -> CommPackets.decode(bad, Fixtures.P));
        assertThrows(IllegalArgumentException.class,
                () -> RetrieveRequest.succession(cid, AH, F.succession.hash(), 3));
    }

    @Test
    void aBundleOfTheNewKey() throws Exception {
        KeyBundle b = KeyBundle.decode(F.bobBundle2().withWork(8).encode());
        assertEquals(6706, b.encode().length);
        assertTrue(b.isReplaced());
        assertEquals(BOB, b.address());
        assertEquals(KeyBundle.bkey(BOB.hash()), b.bkey());
        b.verifyFor(BOB);
        b.verifyForStorage(b.bkey(), NOW);
        b.verifyWith(F.succession);
        // anybody who has seen Bob's old bundle can make one that looks right but for the certificate
        CompositeSignature.PrivateKey thief = CompositeSignature.generate(F.random);
        Succession forged = Succession.create(Address.keyHash(F.bob.publicKey()),
                i2p.tegami.crypto.ReserveKey.generate(F.random), thief.publicKey(), NOW, F.random);
        KeyBundle c = KeyBundle.create(thief, forged, F.bobKem.publicKey(), NOW, NOW + 1000, 0, F.random);
        assertThrows(InvalidPacketException.class, () -> c.verifyFor(BOB));
        assertThrows(InvalidPacketException.class, () -> c.verifyWith(F.succession));
        KeyBundle first = KeyBundle.create(F.bob, F.bobReserve.hash(), F.bobKem.publicKey(), NOW, NOW + 1000, 0, F.random);
        assertFalse(first.isReplaced());
        assertEquals(b.bkey(), first.bkey());
        assertThrows(InvalidPacketException.class, () -> first.verifyWith(F.succession));
        assertThrows(IllegalArgumentException.class,
                () -> KeyBundle.create(F.bob, F.succession, F.bobKem.publicKey(), NOW, NOW + 1000, 0, F.random));
    }

    @Test
    void mailSignedWithTheNewKey() throws Exception {
        Bytes32 msid = Bytes32.random(F.random);
        byte[] msg = {1, 2, 3};
        for (boolean attached : new boolean[] {true, false}) {
            MailHeader h = MailHeader.signed(F.bob2, F.succession.reserveHash(), F.succession, attached, msid, 1,
                    F.bobAh(), 3, MailHeader.messageHash(0, msg), Bytes32.random(F.random), 20_000, F.random);
            assertEquals(5558, h.size());
            i2p.tegami.protocol.data.Fragment f = new i2p.tegami.protocol.data.Fragment(msid, Bytes32.random(F.random),
                    0, 1, h, 0, msg);
            MailHeader r = i2p.tegami.protocol.data.Fragment.decode(f.encode(Fixtures.P.fragmentSize()), Fixtures.P)
                    .header();
            assertTrue(r.isReplaced());
            assertEquals(attached, r.hasCertificate());
            r.verifySignature(msid, 1);
            r.verifyWith(F.succession);
            assertEquals(BOB, r.senderAddress());
            assertArrayEquals(h.signedData(msid, 1), r.signedData(msid, 1));
        }
        MailHeader old = MailHeader.signed(F.bob, F.bobReserve.hash(), msid, 1, F.bobAh(), 3,
                MailHeader.messageHash(0, msg), null, 0, F.random);
        assertEquals(BOB, old.senderAddress());
        assertThrows(InvalidPacketException.class, () -> old.verifyWith(F.succession));
        assertDoesNotThrow(() -> old.verifySignature(msid, 1));
    }
}
