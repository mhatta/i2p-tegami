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
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.IndexCursor;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.relay.ReturnPath;

/**
 * {@code G}: fetch on behalf of a reader, sent only as the INNER of the last
 * layer of an {@code R} (spec 8.3). {@code DTYP u8 (E, I, B or T) ‖ KEY[32]},
 * for an Index also {@code MINPOW u8 ‖ BTIME u64 ‖ BKEY[32]} as in {@code Q},
 * then {@code FLEN u16 ‖ FIRST ‖ RET}. With {@code T} the fetch node asks
 * for the deletion record of KEY ({@code Y}), for delivery confirmation
 * (spec 9.8). The result goes back in a {@code K} to FIRST.
 */
public record FetchRequest(Bytes32 cid, byte dataType, Bytes32 key, int minPow, IndexCursor after,
        I2PDestination first, byte[] returnPath) implements CommPacket {
    public FetchRequest {
        if (dataType != DataPacket.TYPE_DELETION) {
            Requests.checkRetrievableType(dataType);
        }
        if (!Requests.cursorFits(dataType, minPow, after.time(), after.key())) {
            throw new IllegalArgumentException("MINPOW and the cursor do not fit DTYP");
        }
        if (minPow < 0 || minPow > 0xFF) {
            throw new IllegalArgumentException("MINPOW is u8");
        }
        if (returnPath.length % ReturnPath.BLOCK_SIZE != 0 || returnPath.length == 0) {
            throw new IllegalArgumentException("RET must be a whole number of 1,584-byte blocks");
        }
        returnPath = returnPath.clone();
    }

    /** A fetch of an E, a B or a T. */
    public FetchRequest(Bytes32 cid, byte dataType, Bytes32 key, I2PDestination first, byte[] returnPath) {
        this(cid, dataType, key, 0, IndexCursor.START, first, returnPath);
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
        w.u8(dataType).bytes32(key);
        if (Requests.hasCursor(dataType)) {
            w.u8(minPow).u64(after.time()).bytes32(after.key());
        }
        w.var16(first.encoded()).bytes(returnPath);
    }

    static FetchRequest readBody(ByteReader r, Bytes32 cid, ProtocolParams params) throws MalformedPacketException {
        int t = r.u8("DTYP");
        byte dtyp = t == DataPacket.TYPE_DELETION ? DataPacket.TYPE_DELETION : Requests.readRetrievableType(t);
        Bytes32 key = r.bytes32("KEY");
        int minPow = 0;
        IndexCursor after = IndexCursor.START;
        if (Requests.hasCursor(dtyp)) {
            minPow = r.u8("MINPOW");
            after = new IndexCursor(r.u64("BTIME"), r.bytes32("BKEY"));
            if (!Requests.cursorFits(dtyp, minPow, after.time(), after.key())) {
                throw new MalformedPacketException("no such part of a certificate");
            }
        }
        int flen = r.length16("FLEN", I2PDestination.LENGTH);
        I2PDestination first = I2PDestination.parse(r.bytes(flen, "FIRST"));
        byte[] ret = r.bytes(ReturnPath.size(params), "RET");
        return new FetchRequest(cid, dtyp, key, minPow, after, first, ret);
    }
}
