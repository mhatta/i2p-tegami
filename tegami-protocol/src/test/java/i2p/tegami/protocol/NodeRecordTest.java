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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.security.SecureRandom;

import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.crypto.Hashes;
import i2p.tegami.protocol.data.NodeRecord;

class NodeRecordTest {
    private static final Fixtures F = new Fixtures();

    @Test
    void verifiesWithinValidity() throws Exception {
        NodeRecord z = F.node1.record(NOW - DAY, NOW + DAY);
        z.verify(NOW);
        NodeRecord.decode(z.encode()).verify(NOW);
        assertEquals(F.node1.destination, z.destination());
        assertArrayEquals(Hashes.h("tegami/node/v1", F.node1.destination.encoded()), z.nodeId().bytes());
        assertArrayEquals(F.node1.kem.publicKey(), z.relayKemPublicKey());
        assertThrows(InvalidPacketException.class, () -> z.verify(NOW + DAY));
        assertThrows(InvalidPacketException.class, () -> z.verify(NOW - DAY - 1));
    }

    @Test
    void tamperingIsDetected() throws Exception {
        byte[] enc = F.node1.record(NOW - DAY, NOW + DAY).encode();
        // NKEMPK, NSIGPK, PVER, FROM, SIG; offsets after TYPE, VER, DLEN (2) and DEST (391)
        int base = 4 + I2PDestination.LENGTH;
        for (int off : new int[] {base, base + 1216, base + 1216 + 1952, base + 3169 + 7, enc.length - 1}) {
            byte[] bad = enc.clone();
            bad[off] ^= 2; // keeps PVER >= 1
            NodeRecord z = NodeRecord.decode(bad);
            assertThrows(InvalidPacketException.class, () -> z.verify(NOW), "offset " + off);
        }
        // The destination's padding is covered too.
        byte[] bad = enc.clone();
        bad[4 + 10] ^= 1;
        assertThrows(InvalidPacketException.class, () -> NodeRecord.decode(bad).verify(NOW));
    }

    @Test
    void recordMustBeSignedWithTheDestinationKey() {
        CompositeSignature.PrivateKey other = CompositeSignature.generate(new SecureRandom());
        assertThrows(IllegalArgumentException.class, () -> NodeRecord.create(F.node1.destination, other,
                F.node1.kem.publicKey(), 1, NOW, NOW + DAY, new SecureRandom()));
    }

    @Test
    void swappingDestinationBreaksSignature() throws Exception {
        NodeRecord z1 = F.node1.record(NOW - DAY, NOW + DAY);
        byte[] enc = z1.encode();
        byte[] d2 = F.node2.destination.encoded();
        System.arraycopy(d2, 0, enc, 4, d2.length);
        NodeRecord forged = NodeRecord.decode(enc);
        assertThrows(InvalidPacketException.class, () -> forged.verify(NOW));
    }
}
