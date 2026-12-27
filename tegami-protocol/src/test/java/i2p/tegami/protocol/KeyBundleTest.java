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

import static i2p.tegami.protocol.Fixtures.DAY;
import static i2p.tegami.protocol.Fixtures.NOW;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.Hashes;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.DataPackets;
import i2p.tegami.protocol.data.KeyBundle;

class KeyBundleTest {
    private static final Fixtures F = new Fixtures();

    @Test
    void layoutAndChecks() throws Exception {
        KeyBundle b = F.bobBundle();
        byte[] enc = b.encode();
        assertEquals(6642, enc.length);
        assertEquals('B', enc[0]);
        assertEquals(2, enc[1]);
        b.verify();
        b.verifyFor(Address.of(F.bob.publicKey(), F.bobRh));
        assertEquals(Address.of(F.bob.publicKey(), F.bobRh), b.address());
        assertArrayEquals(Hashes.h("tegami/bundle/v1", Address.of(F.bob.publicKey(), F.bobRh).hash()), b.bkey().bytes());
        assertArrayEquals(java.util.Arrays.copyOf(Hashes.h("tegami/kemid/v1", F.bobKem.publicKey()), 8), b.kemId());
        assertTrue(b.isUsableAt(NOW));
        assertFalse(b.isUsableAt(NOW + 29 * DAY));
        assertFalse(b.isUsableAt(NOW - DAY - 1));
    }

    /** The work is for one address and one FROM; it is not under the signature, which readers check. */
    @Test
    void work() throws Exception {
        KeyBundle b = F.bobBundle();
        assertEquals(ProofOfWork.NONE, b.work());
        KeyBundle w = KeyBundle.decode(b.withWork(10).encode());
        w.verifyFor(b.address());
        assertEquals(10, w.work().difficulty());
        assertTrue(w.work().verifyBundle(b.bkey(), b.from()));
        ProofOfWork hard = ProofOfWork.computeBundle(b.bkey(), b.from(), 14);
        assertFalse(hard.verifyBundle(b.bkey(), b.from() + 1));
        assertFalse(hard.verifyBundle(Bytes32.random(F.random), b.from()));
    }

    @Test
    void wrongAddressIsRejected() {
        KeyBundle b = F.bobBundle();
        assertThrows(InvalidPacketException.class, () -> b.verifyFor(Address.of(F.alice.publicKey(), F.bobRh)));
    }

    /** Flipping a bit in any field breaks either the signature, KEMID or a range check. */
    @Test
    void everyFieldIsProtected() throws Exception {
        byte[] enc = F.bobBundle().encode();
        int[] offsets = {2, 33, 34 + 1000, 1986, 1986 + 31, 2018, 2018 + 1215, 3234, 3242, 3250, 3258, 3259, 3323, 6631};
        for (int off : offsets) {
            byte[] bad = enc.clone();
            bad[off] ^= 0x01;
            KeyBundle b = KeyBundle.decode(bad);
            assertThrows(InvalidPacketException.class, b::verify, "offset " + off);
        }
    }

    @Test
    void validityRules() {
        assertThrows(InvalidPacketException.class,
                () -> KeyBundle.create(F.bob, F.bobRh, F.bobKem.publicKey(), NOW, NOW, 0, F.random).verify());
        assertThrows(InvalidPacketException.class,
                () -> KeyBundle.create(F.bob, F.bobRh, F.bobKem.publicKey(), NOW, NOW + 90 * DAY + 1, 0, F.random).verify());
        assertDoesNotThrow(() -> KeyBundle.create(F.bob, F.bobRh, F.bobKem.publicKey(), NOW, NOW + 90 * DAY, 0, F.random)
                .verify());
    }

    @Test
    void storageChecks() throws Exception {
        KeyBundle b = F.bobBundle();
        b.verifyForStorage(b.bkey(), NOW);
        assertThrows(InvalidPacketException.class, () -> b.verifyForStorage(Bytes32.random(F.random), NOW));
        KeyBundle future = KeyBundle.create(F.bob, F.bobRh, F.bobKem.publicKey(), NOW + DAY + 1, NOW + 30 * DAY, 0, F.random);
        assertThrows(InvalidPacketException.class, () -> future.verifyForStorage(future.bkey(), NOW));
        KeyBundle tomorrow = KeyBundle.create(F.bob, F.bobRh, F.bobKem.publicKey(), NOW + DAY, NOW + 30 * DAY, 0, F.random);
        tomorrow.verifyForStorage(tomorrow.bkey(), NOW);
        assertTrue(tomorrow.supersedes(b));
        assertFalse(b.supersedes(tomorrow));
    }

    @Test
    void deterministicVariantIsReproducible() {
        KeyBundle a = KeyBundle.createDeterministic(F.bob, F.bobRh, F.bobKem.publicKey(), NOW, NOW + DAY, 3);
        KeyBundle b = KeyBundle.createDeterministic(F.bob, F.bobRh, F.bobKem.publicKey(), NOW, NOW + DAY, 3);
        assertArrayEquals(a.encode(), b.encode());
    }

    @Test
    void decodeRejectsWrongTypeVersionLength() {
        byte[] enc = F.bobBundle().encode();
        byte[] t = enc.clone();
        t[0] = 'E';
        assertThrows(MalformedPacketException.class, () -> KeyBundle.decode(t));
        byte[] v = enc.clone();
        v[1] = 1; // a bundle of 0.3.0, without RH
        assertThrows(MalformedPacketException.class, () -> KeyBundle.decode(v));
        assertThrows(MalformedPacketException.class, () -> DataPackets.decode(v, Fixtures.P));
        assertEquals(DataPacket.TYPE_BUNDLE, assertDoesNotThrow(() -> DataPackets.decode(enc, Fixtures.P)).type());
        assertThrows(MalformedPacketException.class, () -> KeyBundle.decode(java.util.Arrays.copyOf(enc, 6643)));
    }
}
