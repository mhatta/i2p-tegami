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
import i2p.tegami.protocol.data.EmailPacket;

/**
 * {@code D}: Email delete request. {@code KEY[32] ‖ DA[32]}. The storage node
 * deletes only if {@code H("tegami/dv/v1", DA)} equals the stored {@code DV}.
 */
public record EmailDeleteRequest(Bytes32 cid, Bytes32 key, Bytes32 da) implements CommPacket {
    @Override
    public byte type() {
        return TYPE_EMAIL_DELETE;
    }

    @Override
    public void writeBody(ByteWriter w) {
        w.bytes32(key).bytes32(da);
    }

    /** Whether {@code DA} authorises deleting a packet whose {@code DV} is {@code storedDv}. */
    public boolean authorises(Bytes32 storedDv) {
        return EmailPacket.dvOf(da).constantTimeEquals(storedDv);
    }

    static EmailDeleteRequest readBody(ByteReader r, Bytes32 cid) throws MalformedPacketException {
        return new EmailDeleteRequest(cid, r.bytes32("KEY"), r.bytes32("DA"));
    }
}
