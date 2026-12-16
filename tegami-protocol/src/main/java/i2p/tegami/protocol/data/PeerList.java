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

import java.util.List;

import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.Protocol;

/**
 * Peer list {@code L} (spec 7.5): the answer to {@code F} and {@code A}.
 *
 * <pre>
 * TYPE 'L' ‖ VER ‖ NP u16 (≤ K) ‖ NP × (DLEN u16 ‖ DEST ‖ PVER u8)
 * </pre>
 *
 * Every destination must be an EdDSA destination (spec 6.1).
 */
public record PeerList(List<Peer> peers) implements DataPacket {

    /**
     * @param destination the peer's I2P destination
     * @param protocolVersion the highest protocol version it supports
     */
    public record Peer(I2PDestination destination, int protocolVersion) {
        public Peer {
            if (protocolVersion < 1 || protocolVersion > 0xFF) {
                throw new IllegalArgumentException("PVER out of range");
            }
        }
    }

    public PeerList {
        peers = List.copyOf(peers);
        if (peers.size() > Protocol.K) {
            throw new IllegalArgumentException("a peer list holds at most K = " + Protocol.K + " peers");
        }
    }

    public static PeerList decode(byte[] data) throws MalformedPacketException {
        ByteReader r = new ByteReader(data);
        r.expect(TYPE_PEERS, "peer list TYPE");
        r.expect(Protocol.VERSION, "peer list VER");
        int np = r.u16("NP");
        if (np > Protocol.K) {
            throw new MalformedPacketException("peer list NP " + np + " > K");
        }
        Peer[] peers = new Peer[np];
        for (int i = 0; i < np; i++) {
            int dlen = r.length16("DLEN", I2PDestination.LENGTH);
            I2PDestination d = I2PDestination.parse(r.bytes(dlen, "DEST"));
            int pver = r.u8("PVER");
            if (pver < 1) {
                throw new MalformedPacketException("PVER must be at least 1");
            }
            peers[i] = new Peer(d, pver);
        }
        r.expectEnd("peer list");
        return new PeerList(List.of(peers));
    }

    @Override
    public byte type() {
        return TYPE_PEERS;
    }

    @Override
    public byte[] encode() {
        ByteWriter w = new ByteWriter(4 + peers.size() * (I2PDestination.LENGTH + 3)).u8(TYPE_PEERS)
                .u8(Protocol.VERSION).u16(peers.size());
        for (Peer p : peers) {
            w.var16(p.destination().encoded()).u8(p.protocolVersion());
        }
        return w.toByteArray();
    }
}
