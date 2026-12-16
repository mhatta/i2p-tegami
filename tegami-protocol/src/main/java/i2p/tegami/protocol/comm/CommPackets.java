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
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;

/** Decodes communication packets (spec 8.1, 8.2). */
public final class CommPackets {
    private CommPackets() {
    }

    /**
     * Decodes one communication packet.
     *
     * @throws UnsupportedVersionException if {@code TYPE} is known but {@code VER} is not
     *         (answer requests with status 8)
     * @throws MalformedPacketException    for anything else that is wrong: wrong
     *         prefix, unknown type, bad fields, trailing bytes, more than
     *         {@code MAX_DGRAM} bytes (discard)
     */
    public static CommPacket decode(byte[] data, ProtocolParams params) throws MalformedPacketException {
        if (data.length > Protocol.MAX_DGRAM) {
            throw new MalformedPacketException("packet exceeds MAX_DGRAM");
        }
        if (data.length < CommPacket.HEADER_SIZE) {
            throw new MalformedPacketException("packet shorter than the header");
        }
        ByteReader r = new ByteReader(data);
        for (byte b : CommPacket.PREFIX) {
            if (r.u8("PFX") != (b & 0xFF)) {
                throw new MalformedPacketException("not a Tegami packet");
            }
        }
        byte type = (byte) r.u8("TYPE");
        if (!isKnownType(type)) {
            throw new MalformedPacketException("unknown packet type 0x" + Integer.toHexString(type & 0xFF));
        }
        int ver = r.u8("VER");
        Bytes32 cid = r.bytes32("CID");
        if (ver != Protocol.VERSION) {
            throw new UnsupportedVersionException(type, ver, cid);
        }
        CommPacket p = switch (type) {
            case CommPacket.TYPE_STORE -> StoreRequest.readBody(r, cid, params);
            case CommPacket.TYPE_RETRIEVE -> RetrieveRequest.readBody(r, cid);
            case CommPacket.TYPE_DELETION_QUERY -> DeletionQuery.readBody(r, cid);
            case CommPacket.TYPE_EMAIL_DELETE -> EmailDeleteRequest.readBody(r, cid);
            case CommPacket.TYPE_INDEX_DELETE -> IndexDeleteRequest.readBody(r, cid);
            case CommPacket.TYPE_FIND_CLOSE -> FindCloseNodes.readBody(r, cid);
            case CommPacket.TYPE_PEER_LIST -> new PeerListRequest(cid);
            case CommPacket.TYPE_NODE_RECORD -> new NodeRecordRequest(cid);
            case CommPacket.TYPE_RELAY -> RelayRequest.readBody(r, cid);
            case CommPacket.TYPE_RELAY_RETURN -> RelayReturn.readBody(r, cid, params);
            case CommPacket.TYPE_FETCH -> FetchRequest.readBody(r, cid, params);
            case CommPacket.TYPE_RESPONSE -> Response.readBody(r, cid);
            default -> throw new AssertionError();
        };
        r.expectEnd("packet " + (char) type);
        if (type == CommPacket.TYPE_RELAY && params.relaySize() > 0 && data.length != params.relaySize()) {
            throw new MalformedPacketException("relay request must be RELAY_SIZE bytes");
        }
        return p;
    }

    /** Whether {@code type} is one of the twelve communication packet types. */
    public static boolean isKnownType(byte type) {
        return switch (type) {
            case CommPacket.TYPE_STORE, CommPacket.TYPE_RETRIEVE, CommPacket.TYPE_DELETION_QUERY,
                    CommPacket.TYPE_EMAIL_DELETE, CommPacket.TYPE_INDEX_DELETE, CommPacket.TYPE_FIND_CLOSE,
                    CommPacket.TYPE_PEER_LIST, CommPacket.TYPE_NODE_RECORD, CommPacket.TYPE_RELAY,
                    CommPacket.TYPE_RELAY_RETURN, CommPacket.TYPE_FETCH, CommPacket.TYPE_RESPONSE -> true;
            default -> false;
        };
    }
}
