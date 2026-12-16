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
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.DataPackets;

/**
 * {@code N}: response. {@code STA u8 ‖ DLEN u32 ‖ DATA}. What DATA holds
 * depends on the request (spec 8.2); {@link #dataPacket} decodes it.
 */
public record Response(Bytes32 cid, Status status, byte[] data) implements CommPacket {
    public Response {
        data = data.clone();
    }

    /** A response without data. */
    public static Response of(Bytes32 cid, Status status) {
        return new Response(cid, status, new byte[0]);
    }

    /** A successful response carrying a data packet. */
    public static Response of(Bytes32 cid, DataPacket packet) {
        return new Response(cid, Status.SUCCESS, packet.encode());
    }

    @Override
    public byte[] data() {
        return data.clone();
    }

    /** Decodes DATA as a data packet, or returns {@code null} if there is none. */
    public DataPacket dataPacket(ProtocolParams params) throws MalformedPacketException {
        return data.length == 0 ? null : DataPackets.decode(data, params);
    }

    @Override
    public byte type() {
        return TYPE_RESPONSE;
    }

    @Override
    public void writeBody(ByteWriter w) {
        w.u8(status.code()).var32(data);
    }

    static Response readBody(ByteReader r, Bytes32 cid) throws MalformedPacketException {
        int code = r.u8("STA");
        Status s = Status.of(code);
        if (s == null) {
            throw new MalformedPacketException("unknown status " + code);
        }
        int dlen = r.length32("DLEN", Protocol.MAX_DGRAM);
        return new Response(cid, s, r.bytes(dlen, "DATA"));
    }
}
