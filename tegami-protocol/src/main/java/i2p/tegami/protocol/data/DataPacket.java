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

/**
 * A data packet (spec section 7): stored in the DHT or carried in a response.
 * Every data packet starts with {@code TYPE} (one ASCII letter) and {@code VER}.
 */
public sealed interface DataPacket permits EmailPacket, IndexPacket, KeyBundle, SuccessionPart, DeletionInfo,
        PeerList, NodeRecord {

    byte TYPE_EMAIL = 'E';
    byte TYPE_FRAGMENT = 'U';
    byte TYPE_INDEX = 'I';
    byte TYPE_BUNDLE = 'B';
    byte TYPE_SUCCESSION = 'C';
    byte TYPE_DELETION = 'T';
    byte TYPE_PEERS = 'L';
    byte TYPE_NODE = 'Z';

    /** The {@code TYPE} letter. */
    byte type();

    /** The wire form. */
    byte[] encode();
}
