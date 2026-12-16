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

package i2p.tegami.protocol.fuzz;

import java.util.Arrays;

import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.InvalidPacketException;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.PacketException;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.comm.CommPacket;
import i2p.tegami.protocol.comm.CommPackets;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.DataPackets;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.Fragment;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.NodeRecord;
import i2p.tegami.protocol.relay.RelayLayer;
import i2p.tegami.protocol.relay.ReturnHop;

/**
 * Fuzzing properties shared by the Jazzer targets and {@code FuzzSmokeTest}.
 * <p>
 * For any input, decoding either throws a {@link PacketException} or returns a
 * packet whose encoding decodes again to the same encoding. Any other
 * exception (index out of bounds, negative array size, out of memory,
 * IllegalArgumentException from a constructor that decode should have
 * guarded) is a bug, and so is a failed round trip. The semantic checks are
 * run too and may only fail with {@link InvalidPacketException}.
 */
public final class FuzzSupport {
    static final ProtocolParams P = ProtocolParams.DEFAULT;
    static final long NOW = 1_797_400_000_000L;

    private FuzzSupport() {
    }

    public static void dataPacket(byte[] data) {
        DataPacket p;
        try {
            p = DataPackets.decode(data, P);
        } catch (MalformedPacketException e) {
            return;
        }
        byte[] e1 = p.encode();
        same(data, e1, "data packet (exact)");
        DataPacket q = mustDecode(() -> DataPackets.decode(e1, P));
        same(e1, q.encode(), "data packet");
        semantic(p);
    }

    private static void semantic(DataPacket p) {
        try {
            if (p instanceof KeyBundle b) {
                b.verify();
                b.verifyForStorage(b.bkey(), NOW);
            } else if (p instanceof NodeRecord z) {
                z.verify(NOW);
            } else if (p instanceof EmailPacket e) {
                e.verifyKey();
            } else if (p instanceof IndexPacket i) {
                for (IndexPacket.Entry en : i.entries()) {
                    en.verifyPow(i.mailbox(), 0);
                }
            }
        } catch (InvalidPacketException expected) {
            // fine
        }
    }

    public static void commPacket(byte[] data) {
        CommPacket p;
        try {
            p = CommPackets.decode(data, P);
        } catch (MalformedPacketException e) {
            return;
        }
        byte[] e1 = p.encode();
        same(data, e1, "comm packet (exact)");
        CommPacket q = mustDecode(() -> CommPackets.decode(e1, P));
        same(e1, q.encode(), "comm packet");
    }

    public static void fragment(byte[] data) {
        Fragment f;
        try {
            f = Fragment.decode(data, P);
        } catch (MalformedPacketException e) {
            return;
        }
        byte[] e1 = f.encode(data.length);
        Fragment g = mustDecode(() -> Fragment.decode(e1, P));
        same(e1, g.encode(data.length), "fragment");
        if (f.header() != null) {
            try {
                f.header().verifySignature(f.msid(), f.nfr());
            } catch (InvalidPacketException expected) {
                // fine
            }
        }
    }

    public static void relayLayer(byte[] data) {
        RelayLayer l;
        try {
            l = RelayLayer.decode(data, P);
        } catch (MalformedPacketException e) {
            return;
        }
        byte[] e1 = l.encode();
        same(data, e1, "relay layer (exact)");
        same(e1, mustDecode(() -> RelayLayer.decode(e1, P)).encode(), "relay layer");
    }

    public static void returnHop(byte[] data) {
        byte[] hop = Arrays.copyOf(data, ReturnHop.SIZE);
        ReturnHop h;
        try {
            h = ReturnHop.decode(hop);
        } catch (MalformedPacketException e) {
            return;
        }
        byte[] e1 = h.encode();
        same(e1, mustDecode(() -> ReturnHop.decode(e1)).encode(), "return hop");
    }

    public static void destination(byte[] data) {
        I2PDestination d;
        try {
            d = I2PDestination.parse(data);
        } catch (MalformedPacketException e) {
            return;
        }
        same(data, d.encoded(), "destination");
    }

    interface Decoder<T> {
        T decode() throws PacketException;
    }

    private static <T> T mustDecode(Decoder<T> d) {
        try {
            return d.decode();
        } catch (PacketException e) {
            throw new AssertionError("re-encoded packet does not decode: " + e.getMessage(), e);
        }
    }

    private static void same(byte[] a, byte[] b, String what) {
        if (!Arrays.equals(a, b)) {
            throw new AssertionError(what + ": round trip changed the bytes");
        }
    }
}
