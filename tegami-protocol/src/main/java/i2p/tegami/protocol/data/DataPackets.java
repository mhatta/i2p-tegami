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

package i2p.tegami.protocol.data;

import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;

/**
 * Decodes any data packet by its {@code TYPE}. Unknown types and versions are
 * rejected (spec section 7, MUST discard).
 */
public final class DataPackets {
    private DataPackets() {
    }

    public static DataPacket decode(byte[] data, ProtocolParams params) throws MalformedPacketException {
        if (data.length < 2) {
            throw new MalformedPacketException("data packet too short");
        }
        int version = data[1] & 0xFF;
        if (data[0] == DataPacket.TYPE_BUNDLE ? version != KeyBundle.VERSION && version != KeyBundle.VERSION_REPLACED
                : version != Protocol.VERSION) {
            throw new MalformedPacketException("unknown data packet version " + (data[1] & 0xFF));
        }
        return switch (data[0]) {
            case DataPacket.TYPE_EMAIL -> EmailPacket.decode(data, params);
            case DataPacket.TYPE_INDEX -> IndexPacket.decode(data);
            case DataPacket.TYPE_BUNDLE -> KeyBundle.decode(data);
            case DataPacket.TYPE_SUCCESSION -> SuccessionPart.decode(data);
            case DataPacket.TYPE_DELETION -> DeletionInfo.decode(data);
            case DataPacket.TYPE_PEERS -> PeerList.decode(data);
            case DataPacket.TYPE_NODE -> NodeRecord.decode(data);
            default -> throw new MalformedPacketException("unknown data packet type 0x"
                    + Integer.toHexString(data[0] & 0xFF));
        };
    }
}
