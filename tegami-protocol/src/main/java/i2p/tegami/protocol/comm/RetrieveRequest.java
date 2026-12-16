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

/** {@code Q}: retrieve request. {@code DTYP u8 (E, I or B) ‖ KEY[32]}. The response carries that data packet. */
public record RetrieveRequest(Bytes32 cid, byte dataType, Bytes32 key) implements CommPacket {
    public RetrieveRequest {
        Requests.checkRetrievableType(dataType);
    }

    @Override
    public byte type() {
        return TYPE_RETRIEVE;
    }

    @Override
    public void writeBody(ByteWriter w) {
        w.u8(dataType).bytes32(key);
    }

    static RetrieveRequest readBody(ByteReader r, Bytes32 cid) throws MalformedPacketException {
        return new RetrieveRequest(cid, Requests.readRetrievableType(r.u8("DTYP")), r.bytes32("KEY"));
    }
}
