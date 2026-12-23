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

package i2p.tegami.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.Bytes;
import i2p.tegami.protocol.comm.CommPacket;
import i2p.tegami.protocol.comm.CommPackets;
import i2p.tegami.protocol.comm.DeletionQuery;
import i2p.tegami.protocol.comm.EmailDeleteRequest;
import i2p.tegami.protocol.comm.RelayRequest;
import i2p.tegami.protocol.comm.Response;
import i2p.tegami.protocol.comm.RetrieveRequest;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.protocol.comm.StoreRequest;
import i2p.tegami.protocol.comm.UnsupportedVersionException;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.data.PeerList;

class CommPacketTest {
    private static final Fixtures F = new Fixtures();
    private static final ProtocolParams P = Fixtures.P;

    @Test
    void headerLayout() {
        Bytes32 cid = Bytes32.random(F.random);
        byte[] enc = new DeletionQuery(cid, Bytes32.ZERO).encode();
        assertArrayEquals(Bytes.fromHex("54474d31"), Bytes.slice(enc, 0, 4));
        assertEquals('Y', enc[4]);
        assertEquals(1, enc[5]);
        assertArrayEquals(cid.bytes(), Bytes.slice(enc, 6, 32));
        assertEquals(38 + 32, enc.length);
    }

    @Test
    void headerErrors() {
        byte[] enc = new DeletionQuery(Bytes32.random(F.random), Bytes32.ZERO).encode();
        byte[] pfx = enc.clone();
        pfx[3] = '2';
        assertThrows(MalformedPacketException.class, () -> CommPackets.decode(pfx, P));
        byte[] type = enc.clone();
        type[4] = 'Z'; // a data packet letter, not a communication packet
        assertThrows(MalformedPacketException.class, () -> CommPackets.decode(type, P));
        byte[] ver = enc.clone();
        ver[5] = 2;
        UnsupportedVersionException e = assertThrows(UnsupportedVersionException.class,
                () -> CommPackets.decode(ver, P));
        assertEquals('Y', e.type());
        assertEquals(2, e.version());
        assertArrayEquals(Bytes.slice(enc, 6, 32), e.cid().bytes());
        assertThrows(MalformedPacketException.class, () -> CommPackets.decode(new byte[Protocol.MAX_DGRAM + 1], P));
    }

    @Test
    void storeRequestAcceptsOnlyStorableData() throws Exception {
        Bytes32 cid = Bytes32.random(F.random);
        List<DataPacket> d = F.dataPackets();
        IndexPacket two = (IndexPacket) d.get(3);
        assertThrows(IllegalArgumentException.class, () -> new StoreRequest(cid, two));
        assertThrows(IllegalArgumentException.class, () -> new StoreRequest(cid, d.get(7))); // L
        // A hand-made S carrying an Index with two entries is rejected on decode.
        byte[] forged = new ByteWriter().bytes(CommPacket.PREFIX).u8('S').u8(1).bytes32(cid).var32(two.encode())
                .toByteArray();
        assertThrows(MalformedPacketException.class, () -> CommPackets.decode(forged, P));
        // An E of the wrong size inside S is rejected (EMAIL_SIZE).
        byte[] e = d.get(0).encode();
        byte[] shortE = new ByteWriter().bytes(CommPacket.PREFIX).u8('S').u8(1).bytes32(cid)
                .var32(java.util.Arrays.copyOf(e, e.length - 1)).toByteArray();
        assertThrows(MalformedPacketException.class, () -> CommPackets.decode(shortE, P));
        StoreRequest s = (StoreRequest) CommPackets.decode(new StoreRequest(cid, d.get(0)).encode(), P);
        assertInstanceOf(EmailPacket.class, s.data());
    }

    @Test
    void retrieveTypes() {
        Bytes32 cid = Bytes32.random(F.random);
        assertThrows(IllegalArgumentException.class, () -> new RetrieveRequest(cid, (byte) 'T', cid));
        byte[] enc = new RetrieveRequest(cid, (byte) 'I', cid).encode();
        enc[38] = 'L';
        assertThrows(MalformedPacketException.class, () -> CommPackets.decode(enc, P));
    }

    @Test
    void responses() throws Exception {
        Bytes32 cid = Bytes32.random(F.random);
        PeerList l = (PeerList) F.dataPackets().get(7);
        Response r = (Response) CommPackets.decode(Response.of(cid, l).encode(), P);
        assertEquals(Status.SUCCESS, r.status());
        assertArrayEquals(l.encode(), r.dataPacket(P).encode());
        assertEquals(null, Response.of(cid, Status.NO_DATA).dataPacket(P));
        byte[] bad = Response.of(cid, Status.RATE_LIMITED).encode();
        assertEquals(9, bad[38]);
        bad[38] = 10;
        assertThrows(MalformedPacketException.class, () -> CommPackets.decode(bad, P));
        for (Status s : Status.values()) {
            assertEquals(s, Status.of(s.code()));
        }
    }

    @Test
    void deleteAuthorisation() {
        Bytes32 da = Bytes32.random(F.random);
        EmailDeleteRequest d = new EmailDeleteRequest(Bytes32.random(F.random), Bytes32.random(F.random), da);
        assertEquals(true, d.authorises(EmailPacket.dvOf(da)));
        assertEquals(false, d.authorises(EmailPacket.dvOf(Bytes32.random(F.random))));
    }

    @Test
    void relaySizeIsEnforcedWhenSet() throws Exception {
        ProtocolParams fixed = new ProtocolParams(8192, 3000, 16, 4, 12_000);
        byte[] sealed = new byte[2000];
        RelayRequest r = RelayRequest.padded(Bytes32.random(F.random), sealed, fixed, F.random);
        byte[] enc = r.encode();
        assertEquals(12_000, enc.length);
        CommPackets.decode(enc, fixed);
        assertThrows(MalformedPacketException.class, () -> CommPackets.decode(java.util.Arrays.copyOf(enc, 11_999),
                fixed));
        assertThrows(IllegalArgumentException.class,
                () -> RelayRequest.padded(Bytes32.ZERO, new byte[12_000], fixed, F.random));
        assertEquals(38 + 4 + 2000, RelayRequest.padded(Bytes32.ZERO, sealed, P.unpadded(), F.random).encode().length);
        assertEquals(P.relaySize(), RelayRequest.unpadded(Bytes32.ZERO, sealed).repadded(Bytes32.ZERO, P, F.random)
                .encode().length);
    }

    @Test
    void oversizedPacketsCannotBeEncoded() {
        Response big = new Response(Bytes32.ZERO, Status.SUCCESS, new byte[Protocol.MAX_DGRAM]);
        assertThrows(IllegalStateException.class, big::encode);
    }

    @Test
    void anIndexRequestCarriesItsMinimumAndCursorAndOthersDoNot() throws Exception {
        Bytes32 mbx = Bytes32.random(new java.security.SecureRandom());
        Bytes32 cid = Bytes32.random(new java.security.SecureRandom());
        var c = new i2p.tegami.protocol.data.IndexCursor(5, Bytes32.random(new java.security.SecureRandom()));
        var q = (RetrieveRequest) CommPackets.decode(RetrieveRequest.index(cid, mbx, 7, c).encode(), ProtocolParams.DEFAULT);
        org.junit.jupiter.api.Assertions.assertEquals(7, q.minPow());
        org.junit.jupiter.api.Assertions.assertEquals(c, q.cursor());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new RetrieveRequest(cid, DataPacket.TYPE_EMAIL, mbx, 1, 0, Bytes32.ZERO));
    }
}
