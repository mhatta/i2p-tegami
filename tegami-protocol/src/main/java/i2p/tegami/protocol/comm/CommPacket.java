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

import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.Protocol;

/**
 * A communication packet (spec section 8): one request or response, sent as
 * one Datagram2.
 *
 * <pre>
 * PFX "TGM1" ‖ TYPE u8 ‖ VER u8 ‖ CID[32] ‖ type-specific fields
 * </pre>
 */
public sealed interface CommPacket permits StoreRequest, RetrieveRequest, DeletionQuery, EmailDeleteRequest,
        IndexDeleteRequest, FindCloseNodes, PeerListRequest, NodeRecordRequest, RelayRequest, RelayReturn,
        FetchRequest, Response {

    byte[] PREFIX = {'T', 'G', 'M', '1'};
    int HEADER_SIZE = 4 + 1 + 1 + Bytes32.SIZE; // 38

    byte TYPE_STORE = 'S';
    byte TYPE_RETRIEVE = 'Q';
    byte TYPE_DELETION_QUERY = 'Y';
    byte TYPE_EMAIL_DELETE = 'D';
    byte TYPE_INDEX_DELETE = 'X';
    byte TYPE_FIND_CLOSE = 'F';
    byte TYPE_PEER_LIST = 'A';
    byte TYPE_NODE_RECORD = 'O';
    byte TYPE_RELAY = 'R';
    byte TYPE_RELAY_RETURN = 'K';
    byte TYPE_FETCH = 'G';
    byte TYPE_RESPONSE = 'N';

    /** {@code TYPE}. */
    byte type();

    /** {@code CID}: chosen at random per request, echoed by the response. */
    Bytes32 cid();

    /** Writes the fields after the common header. */
    void writeBody(ByteWriter w);

    /**
     * The wire form.
     *
     * @throws IllegalStateException if it exceeds {@code MAX_DGRAM}
     */
    default byte[] encode() {
        ByteWriter w = new ByteWriter(1024).bytes(PREFIX).u8(type()).u8(Protocol.VERSION).bytes32(cid());
        writeBody(w);
        if (w.size() > Protocol.MAX_DGRAM) {
            throw new IllegalStateException("packet of " + w.size() + " bytes exceeds MAX_DGRAM");
        }
        return w.toByteArray();
    }
}
