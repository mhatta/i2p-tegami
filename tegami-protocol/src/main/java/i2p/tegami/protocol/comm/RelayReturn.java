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
import i2p.tegami.protocol.relay.ReturnPath;

/**
 * {@code K}: relay return (spec 8.3). {@code RET[MAX_RET_HOPS × 1,584] ‖ DLEN u32 ‖ DATA}.
 * See {@link ReturnPath} for how relays process it.
 */
public record RelayReturn(Bytes32 cid, byte[] returnPath, byte[] data) implements CommPacket {
    public RelayReturn {
        if (returnPath.length % ReturnPath.BLOCK_SIZE != 0 || returnPath.length == 0) {
            throw new IllegalArgumentException("RET must be a whole number of 1,584-byte blocks");
        }
        returnPath = returnPath.clone();
        data = data.clone();
    }

    @Override
    public byte[] returnPath() {
        return returnPath.clone();
    }

    @Override
    public byte[] data() {
        return data.clone();
    }

    @Override
    public byte type() {
        return TYPE_RELAY_RETURN;
    }

    @Override
    public void writeBody(ByteWriter w) {
        w.bytes(returnPath).var32(data);
    }

    static RelayReturn readBody(ByteReader r, Bytes32 cid, ProtocolParams params) throws MalformedPacketException {
        byte[] ret = r.bytes(ReturnPath.size(params), "RET");
        int dlen = r.length32("DLEN", Protocol.MAX_DGRAM);
        return new RelayReturn(cid, ret, r.bytes(dlen, "DATA"));
    }
}
