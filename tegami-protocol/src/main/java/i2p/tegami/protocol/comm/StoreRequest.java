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

package i2p.tegami.protocol.comm;

import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.DataPackets;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.SuccessionPart;

/**
 * {@code S}: store request. {@code DLEN u32 ‖ DATA}, where DATA is an Email
 * packet, an Index packet with exactly one entry, or a key bundle.
 */
public record StoreRequest(Bytes32 cid, DataPacket data) implements CommPacket {
    public StoreRequest {
        if (!isStorable(data)) {
            throw new IllegalArgumentException("only E, I with NP = 1, B or C can be stored");
        }
    }

    static boolean isStorable(DataPacket d) {
        return d instanceof EmailPacket || d instanceof KeyBundle || d instanceof SuccessionPart
                || (d instanceof IndexPacket i && i.entries().size() == 1);
    }

    @Override
    public byte type() {
        return TYPE_STORE;
    }

    @Override
    public void writeBody(ByteWriter w) {
        w.var32(data.encode());
    }

    static StoreRequest readBody(ByteReader r, Bytes32 cid, ProtocolParams params) throws MalformedPacketException {
        int dlen = r.length32("DLEN", Protocol.MAX_DGRAM);
        DataPacket d = DataPackets.decode(r.bytes(dlen, "DATA"), params);
        if (!isStorable(d)) {
            throw new MalformedPacketException("store request must carry E, I with NP = 1, B or C");
        }
        return new StoreRequest(cid, d);
    }
}
