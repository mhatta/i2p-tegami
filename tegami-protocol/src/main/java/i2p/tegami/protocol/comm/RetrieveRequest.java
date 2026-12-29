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
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.IndexCursor;

/**
 * {@code Q}: retrieve request. {@code DTYP u8 (E, I, B or C) ‖ KEY[32]}, and for
 * an Index also {@code MINPOW u8 ‖ BTIME u64 ‖ BKEY[32]} (spec 8.2): the
 * response then holds the newest entries whose difficulty is at least
 * {@code MINPOW} and that come after the cursor {@code (BTIME, BKEY)} in the
 * order newest first; a zero cursor starts from the newest. For a C the same
 * fields hold the number of the part, 0 and {@code HC}. The response
 * carries that data packet.
 */
public record RetrieveRequest(Bytes32 cid, byte dataType, Bytes32 key, int minPow, long beforeTime,
        Bytes32 beforeKey) implements CommPacket {
    public RetrieveRequest {
        Requests.checkRetrievableType(dataType);
        if (!Requests.cursorFits(dataType, minPow, beforeTime, beforeKey)) {
            throw new IllegalArgumentException("MINPOW and the cursor do not fit DTYP");
        }
        if (minPow < 0 || minPow > 0xFF || beforeTime < 0) {
            throw new IllegalArgumentException("MINPOW is u8 and BTIME is not negative");
        }
    }

    /** A request for an E or B packet, or for the first page of an Index with no minimum. */
    public RetrieveRequest(Bytes32 cid, byte dataType, Bytes32 key) {
        this(cid, dataType, key, 0, 0, Bytes32.ZERO);
    }

    /** A request for one page of an Index. */
    public static RetrieveRequest index(Bytes32 cid, Bytes32 mbx, int minPow, IndexCursor after) {
        IndexCursor c = after == null ? IndexCursor.START : after;
        return new RetrieveRequest(cid, DataPacket.TYPE_INDEX, mbx, minPow, c.time(), c.key());
    }

    /** A request for one part of the certificate {@code hc} that is stored at {@code bkey}. */
    public static RetrieveRequest succession(Bytes32 cid, Bytes32 bkey, Bytes32 hc, int part) {
        return new RetrieveRequest(cid, DataPacket.TYPE_SUCCESSION, bkey, part, 0, hc);
    }

    /** The cursor of an Index request. */
    public IndexCursor cursor() {
        return new IndexCursor(beforeTime, beforeKey);
    }

    @Override
    public byte type() {
        return TYPE_RETRIEVE;
    }

    @Override
    public void writeBody(ByteWriter w) {
        w.u8(dataType).bytes32(key);
        if (Requests.hasCursor(dataType)) {
            w.u8(minPow).u64(beforeTime).bytes32(beforeKey);
        }
    }

    static RetrieveRequest readBody(ByteReader r, Bytes32 cid) throws MalformedPacketException {
        byte type = Requests.readRetrievableType(r.u8("DTYP"));
        Bytes32 key = r.bytes32("KEY");
        if (!Requests.hasCursor(type)) {
            return new RetrieveRequest(cid, type, key);
        }
        int minPow = r.u8("MINPOW");
        long time = r.u64("BTIME");
        Bytes32 before = r.bytes32("BKEY");
        if (!Requests.cursorFits(type, minPow, time, before)) {
            throw new MalformedPacketException("no such part of a certificate");
        }
        return new RetrieveRequest(cid, type, key, minPow, time, before);
    }
}
