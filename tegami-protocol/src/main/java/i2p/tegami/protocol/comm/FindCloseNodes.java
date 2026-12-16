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

/** {@code F}: find close nodes. {@code KEY[32]}. Answered with {@code L}: up to K nodes close to KEY. */
public record FindCloseNodes(Bytes32 cid, Bytes32 key) implements CommPacket {
    @Override
    public byte type() {
        return TYPE_FIND_CLOSE;
    }

    @Override
    public void writeBody(ByteWriter w) {
        w.bytes32(key);
    }

    static FindCloseNodes readBody(ByteReader r, Bytes32 cid) throws MalformedPacketException {
        return new FindCloseNodes(cid, r.bytes32("KEY"));
    }
}
