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
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.relay.ReturnPath;

/**
 * {@code G}: fetch-on-behalf request, only ever sent as the innermost layer of
 * a relay request (spec 8.3).
 * {@code DTYP u8 ‖ KEY[32] ‖ FLEN u16 ‖ FIRST ‖ RET[MAX_RET_HOPS × 1,584]}.
 * The fetching node retrieves the data and sends it in a {@code K} to {@code FIRST}.
 */
public record FetchRequest(Bytes32 cid, byte dataType, Bytes32 key, I2PDestination first, byte[] returnPath)
        implements CommPacket {
    public FetchRequest {
        Requests.checkRetrievableType(dataType);
        if (returnPath.length % ReturnPath.BLOCK_SIZE != 0 || returnPath.length == 0) {
            throw new IllegalArgumentException("RET must be a whole number of 1,584-byte blocks");
        }
        returnPath = returnPath.clone();
    }

    @Override
    public byte[] returnPath() {
        return returnPath.clone();
    }

    @Override
    public byte type() {
        return TYPE_FETCH;
    }

    @Override
    public void writeBody(ByteWriter w) {
        w.u8(dataType).bytes32(key).var16(first.encoded()).bytes(returnPath);
    }

    static FetchRequest readBody(ByteReader r, Bytes32 cid, ProtocolParams params) throws MalformedPacketException {
        byte dtyp = Requests.readRetrievableType(r.u8("DTYP"));
        Bytes32 key = r.bytes32("KEY");
        int flen = r.length16("FLEN", I2PDestination.LENGTH);
        I2PDestination first = I2PDestination.parse(r.bytes(flen, "FIRST"));
        byte[] ret = r.bytes(ReturnPath.size(params), "RET");
        return new FetchRequest(cid, dtyp, key, first, ret);
    }
}
