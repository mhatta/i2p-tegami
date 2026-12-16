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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.DecryptionException;
import i2p.tegami.protocol.comm.CommPackets;
import i2p.tegami.protocol.comm.DeletionQuery;
import i2p.tegami.protocol.comm.FetchRequest;
import i2p.tegami.protocol.comm.PeerListRequest;
import i2p.tegami.protocol.comm.RelayRequest;
import i2p.tegami.protocol.comm.RelayReturn;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.relay.RelayLayer;
import i2p.tegami.protocol.relay.ReturnHop;
import i2p.tegami.protocol.relay.ReturnPath;

class RelayTest {
    private static final Fixtures F = new Fixtures();
    private static final ProtocolParams P = Fixtures.P;

    /** Sender → node1 → node2 → DHT: each relay opens exactly one layer. */
    @Test
    void onionOfTwoRelays() throws Exception {
        DeletionQuery y = new DeletionQuery(Bytes32.random(F.random), Bytes32.random(F.random));
        RelayRequest toNode2 = RelayRequest.padded(Bytes32.random(F.random),
                RelayLayer.execute(60, y).seal(F.node2.kem.publicKey(), F.random), P, F.random);
        RelayRequest toNode1 = RelayRequest.padded(Bytes32.random(F.random),
                RelayLayer.forward(30, F.node2.destination, toNode2).seal(F.node1.kem.publicKey(), F.random), P,
                F.random);

        RelayRequest atNode1 = (RelayRequest) CommPackets.decode(toNode1.encode(), P);
        RelayLayer l1 = RelayLayer.open(F.node1.kem.seed(), atNode1.sealed(), P);
        assertEquals(RelayLayer.FORWARD, l1.action());
        assertEquals(30, l1.delaySeconds());
        assertEquals(F.node2.destination, l1.next());
        assertThrows(DecryptionException.class, () -> RelayLayer.open(F.node2.kem.seed(), atNode1.sealed(), P));

        RelayRequest atNode2 = (RelayRequest) l1.inner();
        RelayLayer l2 = RelayLayer.open(F.node2.kem.seed(), atNode2.sealed(), P);
        assertEquals(RelayLayer.EXECUTE, l2.action());
        assertArrayEquals(y.encode(), l2.inner().encode());
    }

    @Test
    void layerRules() throws Exception {
        PeerListRequest a = new PeerListRequest(Bytes32.ZERO);
        DeletionQuery y = new DeletionQuery(Bytes32.ZERO, Bytes32.ZERO);
        assertThrows(IllegalArgumentException.class, () -> RelayLayer.execute(0, a));              // A not executable
        assertThrows(IllegalArgumentException.class, () -> new RelayLayer(1, 0, F.node1.destination, y)); // forward needs R
        assertThrows(IllegalArgumentException.class, () -> new RelayLayer(2, 0, F.node1.destination, y)); // NLEN must be 0
        assertThrows(IllegalArgumentException.class, () -> new RelayLayer(3, 0, null, y));
        // the same rules on decode
        byte[] layer = RelayLayer.execute(0, y).encode();
        byte[] forward = layer.clone();
        forward[0] = 1;
        assertThrows(MalformedPacketException.class, () -> RelayLayer.decode(forward, P));
        byte[] withA = new ByteWriter().u8(2).u32(0).u16(0).var32(a.encode()).toByteArray();
        assertThrows(MalformedPacketException.class, () -> RelayLayer.decode(withA, P));
        assertEquals(y.encode().length + 11, layer.length);
    }

    /** Return path over two hops: relays process K, the owner unwraps (spec 8.3). */
    @Test
    void returnPathTwoHops() throws Exception {
        byte[] k1 = new byte[32];
        byte[] k2 = new byte[32];
        F.random.nextBytes(k1);
        F.random.nextBytes(k2);
        I2PDestination owner = I2PDestination.build(F.bob.publicKey().ed25519(), 4, (byte) 1);
        byte[] ret = ReturnPath.build(List.of(
                new ReturnPath.Leg(F.node1.kem.publicKey(), new ReturnHop(false, F.node2.destination, k1, 3)),
                new ReturnPath.Leg(F.node2.kem.publicKey(), new ReturnHop(true, owner, k2, 4))), P, F.random);
        assertEquals(4 * 1584, ret.length);

        FetchRequest g = new FetchRequest(Bytes32.random(F.random), DataPacket.TYPE_INDEX, Bytes32.random(F.random),
                F.node1.destination, ret);
        FetchRequest g2 = (FetchRequest) CommPackets.decode(g.encode(), P);
        byte[] result = F.dataPackets().get(3).encode();

        RelayReturn kAt1 = new RelayReturn(Bytes32.random(F.random), g2.returnPath(), result);
        ReturnPath.Processed p1 = ReturnPath.process(F.node1.kem.seed(), kAt1.returnPath(), kAt1.data(), P, F.random);
        assertFalse(p1.hop().last());
        assertEquals(F.node2.destination, p1.hop().next());
        assertEquals(3, p1.hop().delaySeconds());
        assertEquals(ret.length, p1.returnPath().length);
        assertArrayEquals(Bytes.slice(ret, 1584, 1584), Bytes.slice(p1.returnPath(), 0, 1584), "blocks shift left");
        assertEquals(result.length + 16, p1.data().length);

        RelayReturn kAt2 = (RelayReturn) CommPackets.decode(
                new RelayReturn(Bytes32.random(F.random), p1.returnPath(), p1.data()).encode(), P);
        ReturnPath.Processed p2 = ReturnPath.process(F.node2.kem.seed(), kAt2.returnPath(), kAt2.data(), P, F.random);
        assertTrue(p2.hop().last());
        assertEquals(owner, p2.hop().next());

        assertArrayEquals(result, ReturnPath.unwrap(List.of(k1, k2), p2.data()));
        assertThrows(DecryptionException.class, () -> ReturnPath.unwrap(List.of(k2, k1), p2.data()));
        // A relay that is not on the path cannot open the first block.
        assertThrows(DecryptionException.class,
                () -> ReturnPath.process(F.node2.kem.seed(), ret, result, P, F.random));
    }

    @Test
    void returnPathRules() {
        byte[] k = new byte[32];
        ReturnHop notLast = new ReturnHop(false, F.node1.destination, k, 0);
        ReturnHop last = new ReturnHop(true, F.node1.destination, k, 0);
        byte[] pk = F.node1.kem.publicKey();
        assertThrows(IllegalArgumentException.class,
                () -> ReturnPath.build(List.of(new ReturnPath.Leg(pk, notLast)), P, F.random));
        assertThrows(IllegalArgumentException.class, () -> ReturnPath.build(List.of(
                new ReturnPath.Leg(pk, last), new ReturnPath.Leg(pk, last)), P, F.random));
        assertThrows(IllegalArgumentException.class, () -> ReturnPath.build(java.util.Collections.nCopies(5,
                new ReturnPath.Leg(pk, last)), P, F.random));
        assertEquals(448, last.encode().length);
        assertEquals(409, ReturnHop.MAX_NEXT);
        assertThrows(IllegalArgumentException.class, () -> new RelayReturn(Bytes32.ZERO, new byte[1583], new byte[0]));
    }

    @Test
    void returnHopDecode() throws Exception {
        byte[] k = new byte[32];
        F.random.nextBytes(k);
        ReturnHop h = new ReturnHop(true, F.node2.destination, k, 77);
        ReturnHop g = ReturnHop.decode(h.encode());
        assertTrue(g.last());
        assertEquals(F.node2.destination, g.next());
        assertArrayEquals(k, g.key());
        assertEquals(77, g.delaySeconds());
        byte[] fin2 = h.encode();
        fin2[0] = 2;
        assertThrows(MalformedPacketException.class, () -> ReturnHop.decode(fin2));
        assertThrows(MalformedPacketException.class, () -> ReturnHop.decode(new byte[447]));
        assertInstanceOf(ReturnHop.class, ReturnHop.decode(h.encode()));
    }
}
