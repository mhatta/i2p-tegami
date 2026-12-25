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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.Base32;
import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.Hashes;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.data.PeerList;

/** Destinations, mailboxes, proof of work, Index and peer list rules. */
class SmallPartsTest {
    private static final Fixtures F = new Fixtures();

    @Test
    void destinationLayout() throws Exception {
        byte[] ed = F.alice.publicKey().ed25519();
        I2PDestination d = I2PDestination.build(ed, 0, (byte) 0x77);
        byte[] enc = d.encoded();
        assertEquals(391, enc.length);
        // Ed25519 key right-justified in the 128-byte signing key field (bytes 256..383)
        assertArrayEquals(ed, Bytes.slice(enc, 352, 32));
        assertArrayEquals(Bytes.fromHex("05000400070000"), Bytes.slice(enc, 384, 7));
        I2PDestination p = I2PDestination.parse(enc);
        assertArrayEquals(ed, p.ed25519PublicKey());
        assertEquals(d, p);
        assertArrayEquals(Hashes.h("tegami/node/v1", enc), p.nodeId().bytes());
        assertEquals(Base32.encode(Hashes.sha256(enc)) + ".b32.i2p", p.b32());
    }

    @Test
    void destinationRejectsOtherShapes() {
        byte[] enc = I2PDestination.build(F.alice.publicKey().ed25519(), 4, (byte) 0).encoded();
        assertThrows(MalformedPacketException.class, () -> I2PDestination.parse(java.util.Arrays.copyOf(enc, 387)));
        byte[] nullCert = enc.clone();
        nullCert[384] = 0;
        assertThrows(MalformedPacketException.class, () -> I2PDestination.parse(nullCert));
        // certificate: type 384, length 385..386, signing type 387..388, crypto type 389..390
        byte[] dsa = enc.clone();
        dsa[388] = 0; // DSA_SHA1
        assertThrows(MalformedPacketException.class, () -> I2PDestination.parse(dsa));
        byte[] redDsa = enc.clone();
        redDsa[388] = 11;
        assertThrows(MalformedPacketException.class, () -> I2PDestination.parse(redDsa));
        byte[] certLen = enc.clone();
        certLen[386] = 5;
        assertThrows(MalformedPacketException.class, () -> I2PDestination.parse(certLen));
    }

    @Test
    void mailboxKeys() {
        Bytes32 ah = Bytes32.random(F.random);
        assertArrayEquals(Hashes.h("tegami/mbx/pub/v1", ah.bytes(), Bytes.u32(20_803)), Mailboxes.pub(ah, 20_803).bytes());
        assertArrayEquals(Hashes.h("tegami/mbx/pair/v1", ah.bytes(), Bytes.u32(1)), Mailboxes.pair(ah, 1).bytes());
        assertFalse(Mailboxes.pub(ah, 1).equals(Mailboxes.pub(ah, 2)));
        assertFalse(Mailboxes.pub(ah, 1).equals(Mailboxes.pair(ah, 1)));
        assertEquals(20_803, Protocol.epoch(Fixtures.NOW));
        assertEquals(0, Protocol.epoch(Protocol.EPOCH_MILLIS - 1));
    }

    @Test
    void proofOfWork() throws Exception {
        Bytes32 mbx = Bytes32.random(F.random);
        Bytes32 key = Bytes32.random(F.random);
        for (int diff : new int[] {1, 8, 16}) {
            ProofOfWork pow = ProofOfWork.compute(mbx, key, diff);
            assertTrue(pow.verify(mbx, key));
            assertEquals(diff, pow.difficulty());
            byte[] h = ProofOfWork.hash(mbx, key, diff, pow.nonce());
            for (int b = 0; b < diff; b++) {
                assertEquals(0, (h[b / 8] >> (7 - b % 8)) & 1);
            }
            if (diff >= 16) { // a wrong input passes with probability 2^-diff
                assertFalse(pow.verify(Bytes32.random(F.random), key), "bound to MBX");
                assertFalse(pow.verify(mbx, Bytes32.random(F.random)), "bound to KEY");
            }
            assertEquals(pow, ProofOfWork.read(new ByteReader(pow.encode())));
            assertEquals(10, pow.encode().length);
        }
        assertTrue(ProofOfWork.NONE.verify(mbx, key));
        assertEquals(0, ProofOfWork.NONE.difficulty());
        assertArrayEquals(new byte[10], ProofOfWork.NONE.encode());
        assertFalse(new ProofOfWork(0, 1, 0).verify(mbx, key));
        assertFalse(new ProofOfWork(0, 0, 5).verify(mbx, key));
        assertFalse(new ProofOfWork(2, 8, 0).verify(mbx, key));
        assertFalse(new ProofOfWork(7, 8, 0).verify(mbx, key));
    }

    @Test
    void indexEntryPowChecks() throws Exception {
        Bytes32 mbx = Bytes32.random(F.random);
        Bytes32 key = Bytes32.random(F.random);
        IndexPacket.Entry e = new IndexPacket.Entry(key, Bytes32.random(F.random), 0, ProofOfWork.compute(mbx, key, 10));
        e.verifyPow(mbx, 10);
        e.verifyPow(mbx, 0);
        assertThrows(InvalidPacketException.class, () -> e.verifyPow(mbx, 11));
        assertThrows(InvalidPacketException.class, () -> e.verifyPow(Bytes32.random(F.random), 0));
        IndexPacket.Entry none = new IndexPacket.Entry(key, key, 0, ProofOfWork.NONE);
        none.verifyPow(mbx, 0);
        assertThrows(InvalidPacketException.class, () -> none.verifyPow(mbx, 1));
    }

    @Test
    void indexAndPeerListLengths() {
        Bytes32 mbx = Bytes32.random(F.random);
        byte[] one = IndexPacket.forStore(mbx, mbx, mbx, ProofOfWork.NONE).encode();
        assertEquals(36 + 82, one.length);
        byte[] np2 = one.clone();
        np2[35] = 2;
        assertThrows(MalformedPacketException.class, () -> IndexPacket.decode(np2));
        byte[] u64neg = one.clone();
        u64neg[36 + 64] = (byte) 0x80; // TIME with the top bit set
        assertThrows(MalformedPacketException.class, () -> IndexPacket.decode(u64neg));

        byte[] peers = new PeerList(List.of(new PeerList.Peer(F.node1.destination, 1))).encode();
        byte[] np21 = peers.clone();
        np21[3] = 21;
        assertThrows(MalformedPacketException.class, () -> PeerList.decode(np21));
        byte[] pver0 = peers.clone();
        pver0[pver0.length - 1] = 0;
        assertThrows(MalformedPacketException.class, () -> PeerList.decode(pver0));
        assertThrows(IllegalArgumentException.class, () -> new PeerList(java.util.Collections.nCopies(21,
                new PeerList.Peer(F.node1.destination, 1))));
    }

    @Test
    void paramsValidation() {
        assertEquals(6960, ProtocolParams.DEFAULT.fragmentSize());
        assertThrows(IllegalArgumentException.class, () -> new ProtocolParams(1000, 3000, 16, 4, 0));
        assertThrows(IllegalArgumentException.class, () -> new ProtocolParams(8192, 3000, 3001, 4, 0));
        assertThrows(IllegalArgumentException.class, () -> new ProtocolParams(8192, 3000, 16, 0, 0));
    }
}
