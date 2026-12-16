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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import i2p.tegami.protocol.comm.CommPacket;
import i2p.tegami.protocol.comm.CommPackets;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.DataPackets;

/** Every packet type survives encode → decode → encode unchanged, and no prefix of it decodes. */
class RoundTripTest {
    private static final Fixtures F = new Fixtures();

    @Test
    void dataPackets() throws Exception {
        for (DataPacket p : F.dataPackets()) {
            byte[] enc = p.encode();
            DataPacket q = DataPackets.decode(enc, Fixtures.P);
            assertEquals(p.getClass(), q.getClass());
            assertArrayEquals(enc, q.encode(), p.getClass().getSimpleName());
        }
    }

    @Test
    void commPackets() throws Exception {
        for (CommPacket p : F.commPackets()) {
            byte[] enc = p.encode();
            assertTrue(enc.length <= Protocol.MAX_DGRAM);
            CommPacket q = CommPackets.decode(enc, Fixtures.P);
            assertEquals(p.getClass(), q.getClass());
            assertEquals(p.cid(), q.cid());
            assertArrayEquals(enc, q.encode(), p.getClass().getSimpleName());
        }
    }

    /** Truncating any packet (except a relay request's random tail) makes it undecodable. */
    @Test
    void truncationIsRejected() {
        for (DataPacket p : F.dataPackets()) {
            byte[] enc = p.encode();
            for (int cut : new int[] {0, 1, 2, enc.length / 2, enc.length - 1}) {
                byte[] t = java.util.Arrays.copyOf(enc, cut);
                assertThrows(MalformedPacketException.class, () -> DataPackets.decode(t, Fixtures.P),
                        p.getClass().getSimpleName() + " cut at " + cut);
            }
        }
        for (CommPacket p : F.commPackets()) {
            if (p.type() == CommPacket.TYPE_RELAY) {
                continue;
            }
            byte[] enc = p.encode();
            for (int cut : new int[] {0, 37, enc.length - 1}) {
                if (cut >= enc.length) {
                    continue;
                }
                byte[] t = java.util.Arrays.copyOf(enc, cut);
                assertThrows(MalformedPacketException.class, () -> CommPackets.decode(t, Fixtures.P),
                        p.getClass().getSimpleName() + " cut at " + cut);
            }
        }
    }

    /** A trailing byte makes every packet undecodable (relay requests: the byte joins TPAD). */
    @Test
    void trailingBytesAreRejected() {
        for (DataPacket p : F.dataPackets()) {
            byte[] t = java.util.Arrays.copyOf(p.encode(), p.encode().length + 1);
            assertThrows(MalformedPacketException.class, () -> DataPackets.decode(t, Fixtures.P));
        }
        for (CommPacket p : F.commPackets()) {
            if (p.type() == CommPacket.TYPE_RELAY) {
                continue;
            }
            byte[] t = java.util.Arrays.copyOf(p.encode(), p.encode().length + 1);
            assertThrows(MalformedPacketException.class, () -> CommPackets.decode(t, Fixtures.P),
                    p.getClass().getSimpleName());
        }
    }
}
