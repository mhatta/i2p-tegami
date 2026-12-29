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

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.crypto.XWing;
import i2p.tegami.protocol.comm.CommPacket;
import i2p.tegami.protocol.comm.DeletionQuery;
import i2p.tegami.protocol.comm.EmailDeleteRequest;
import i2p.tegami.protocol.comm.FetchRequest;
import i2p.tegami.protocol.comm.FindCloseNodes;
import i2p.tegami.protocol.comm.IndexDeleteRequest;
import i2p.tegami.protocol.comm.NodeRecordRequest;
import i2p.tegami.protocol.comm.PeerListRequest;
import i2p.tegami.protocol.comm.RelayRequest;
import i2p.tegami.protocol.comm.RelayReturn;
import i2p.tegami.protocol.comm.Response;
import i2p.tegami.protocol.comm.RetrieveRequest;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.protocol.comm.StoreRequest;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.DeletionInfo;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.Fragment;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.MailHeader;
import i2p.tegami.protocol.data.NodeRecord;
import i2p.tegami.protocol.data.PeerList;
import i2p.tegami.protocol.relay.RelayLayer;
import i2p.tegami.protocol.relay.ReturnHop;
import i2p.tegami.protocol.relay.ReturnPath;

/** Valid sample packets of every kind, for round-trip tests and as fuzzing seeds. */
public final class Fixtures {
    public static final ProtocolParams P = ProtocolParams.DEFAULT;
    public static final long NOW = 1_797_400_000_000L; // 2026-12-16
    public static final long DAY = Protocol.EPOCH_MILLIS;

    public final SecureRandom random = new SecureRandom();
    public final CompositeSignature.PrivateKey alice = CompositeSignature.generate(random);
    public final CompositeSignature.PrivateKey bob = CompositeSignature.generate(random);
    public final byte[] aliceRh = Bytes32.random(random).bytes();
    public final byte[] bobRh = Bytes32.random(random).bytes();
    /** Bob, after he replaced his signing key. */
    public final CompositeSignature.PrivateKey bob2 = CompositeSignature.generate(random);
    public final i2p.tegami.crypto.ReserveKey bobReserve = i2p.tegami.crypto.ReserveKey.generate(random);
    public final i2p.tegami.protocol.data.Succession succession = i2p.tegami.protocol.data.Succession.create(
            Address.keyHash(bob.publicKey()), bobReserve, bob2.publicKey(), NOW, random);
    public final XWing.KeyPair bobKem = XWing.generateKeyPair(random);
    public final Node node1 = new Node(random);
    public final Node node2 = new Node(random);

    /** A node: destination, composite node key, relay KEM key. */
    public static final class Node {
        public final CompositeSignature.PrivateKey key;
        public final I2PDestination destination;
        public final XWing.KeyPair kem;

        Node(SecureRandom random) {
            key = CompositeSignature.generate(random);
            destination = I2PDestination.build(key.publicKey().ed25519(), 4, (byte) random.nextInt());
            kem = XWing.generateKeyPair(random);
        }

        public NodeRecord record(long from, long until) {
            return NodeRecord.create(destination, key, kem.publicKey(), 1, from, until, new SecureRandom());
        }
    }

    public Bytes32 bobAh() {
        return Bytes32.of(Address.of(bob.publicKey(), bobRh).hash());
    }

    public KeyBundle bobBundle() {
        return KeyBundle.create(bob, bobRh, bobKem.publicKey(), NOW - DAY, NOW + 29 * DAY, 12, random);
    }

    public KeyBundle bobBundle2() {
        return KeyBundle.create(bob2, succession, bobKem.publicKey(), NOW, NOW + 30 * DAY, 12, random);
    }

    /** Fragment 0 of a signed mail from alice to bob, with a pair proposal. */
    public Fragment fragment0(Bytes32 msid, int nfr, byte[] msgAll) {
        MailHeader h = MailHeader.signed(alice, aliceRh, msid, nfr, bobAh(), msgAll.length,
                MailHeader.messageHash(Fragment.CALG_NONE, msgAll), Bytes32.random(random), 20_800, random);
        int cap = Fragment.capacity(P.fragmentSize(), h);
        byte[] part = java.util.Arrays.copyOf(msgAll, Math.min(cap, msgAll.length));
        return new Fragment(msid, Bytes32.random(random), 0, nfr, h, Fragment.CALG_NONE, part);
    }

    public Fragment fragment(Bytes32 msid, int frid, int nfr, byte[] part) {
        return new Fragment(msid, Bytes32.random(random), frid, nfr, null, Fragment.CALG_NONE, part);
    }

    public EmailPacket email(Fragment f) {
        return EmailPacket.seal(f, bobKem.publicKey(), P, random);
    }

    public List<DataPacket> dataPackets() {
        Bytes32 msid = Bytes32.random(random);
        Fragment f0 = fragment0(msid, 2, "Subject: hi\r\n\r\nhello".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        EmailPacket e = email(f0);
        Bytes32 mbx = Mailboxes.pub(bobAh(), Protocol.epoch(NOW));
        List<DataPacket> out = new ArrayList<>();
        out.add(e);
        out.add(e.withTime(NOW));
        out.add(IndexPacket.forStore(mbx, e.key(), e.dv(), ProofOfWork.compute(mbx, e.key(), 8)));
        out.add(new IndexPacket(mbx, List.of(
                new IndexPacket.Entry(e.key(), e.dv(), NOW, ProofOfWork.NONE),
                new IndexPacket.Entry(Bytes32.random(random), Bytes32.random(random), NOW + 1, ProofOfWork.NONE))));
        out.add(new IndexPacket(mbx, List.of()));
        out.add(bobBundle());
        out.add(new DeletionInfo(List.of(new DeletionInfo.Entry(e.key(), f0.da(), NOW))));
        out.add(new PeerList(List.of(new PeerList.Peer(node1.destination, 1), new PeerList.Peer(node2.destination, 1))));
        out.add(new PeerList(List.of()));
        out.add(node1.record(NOW - DAY, NOW + 29 * DAY));
        out.add(bobBundle2());
        out.addAll(succession.parts());
        return out;
    }

    public List<CommPacket> commPackets() {
        List<DataPacket> d = dataPackets();
        EmailPacket e = (EmailPacket) d.get(0);
        IndexPacket i1 = (IndexPacket) d.get(2);
        Bytes32 cid = Bytes32.random(random);
        List<CommPacket> out = new ArrayList<>();
        out.add(new StoreRequest(cid, e));
        out.add(new StoreRequest(cid, i1));
        out.add(new StoreRequest(cid, d.get(5)));
        out.add(new RetrieveRequest(cid, DataPacket.TYPE_EMAIL, e.key()));
        out.add(new RetrieveRequest(cid, DataPacket.TYPE_BUNDLE, Bytes32.random(random)));
        out.add(RetrieveRequest.index(cid, i1.mailbox(), 12, null));
        out.add(RetrieveRequest.index(cid, i1.mailbox(), 0,
                new i2p.tegami.protocol.data.IndexCursor(1_797_400_000_000L, Bytes32.random(random))));
        out.add(new DeletionQuery(cid, e.key()));
        out.add(new EmailDeleteRequest(cid, e.key(), Bytes32.random(random)));
        out.add(new IndexDeleteRequest(cid, i1.mailbox(), List.of(
                new IndexDeleteRequest.Item(e.key(), Bytes32.random(random)))));
        out.add(new FindCloseNodes(cid, Bytes32.random(random)));
        out.add(new PeerListRequest(cid));
        out.add(new NodeRecordRequest(cid));
        out.add(Response.of(cid, Status.SUCCESS));
        out.add(Response.of(cid, Status.NO_DATA));
        out.add(Response.of(cid, d.get(7)));
        out.add(Response.of(cid, e));
        byte[] ret = returnPath();
        FetchRequest g = new FetchRequest(cid, DataPacket.TYPE_INDEX, i1.mailbox(), node1.destination, ret);
        out.add(g);
        out.add(new RelayReturn(cid, ret, new byte[] {1, 2, 3}));
        RelayRequest inner = RelayRequest.unpadded(cid,
                RelayLayer.execute(30, g).seal(node2.kem.publicKey(), random));
        out.add(RelayRequest.padded(Bytes32.random(random),
                RelayLayer.forward(10, node2.destination, inner).seal(node1.kem.publicKey(), random), P, random));
        return out;
    }

    /** A two-hop return path node1 → node2 → owner (the owner is node2's destination for simplicity). */
    public byte[] returnPath() {
        byte[] k1 = new byte[32];
        byte[] k2 = new byte[32];
        random.nextBytes(k1);
        random.nextBytes(k2);
        return ReturnPath.build(List.of(
                new ReturnPath.Leg(node1.kem.publicKey(), new ReturnHop(false, node2.destination, k1, 5)),
                new ReturnPath.Leg(node2.kem.publicKey(), new ReturnHop(true, node1.destination, k2, 7))), P, random);
    }
}
