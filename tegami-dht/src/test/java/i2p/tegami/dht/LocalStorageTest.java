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

package i2p.tegami.dht;

import static i2p.tegami.dht.TestPackets.DAY;
import static i2p.tegami.dht.TestPackets.P;
import static i2p.tegami.dht.TestPackets.R;
import static i2p.tegami.dht.TestPackets.T0;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.ProofOfWork;
import i2p.tegami.protocol.comm.IndexDeleteRequest;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.DataPackets;
import i2p.tegami.protocol.data.DeletionInfo;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.transport.Reply;

/** Storage-node rules (spec 4.3, 7.1, 7.3, 7.7, 8.2), run against each {@link PacketStore}. */
abstract class LocalStorageTest {
    DhtConfig config = DhtConfig.DEFAULT;
    PacketStore store;
    LocalStorage s;

    abstract PacketStore newStore() throws Exception;

    @BeforeEach
    void setUp() throws Exception {
        store = newStore();
        s = new LocalStorage(store, config);
    }

    static DataPacket data(Reply r) throws Exception {
        assertEquals(Status.SUCCESS, r.status());
        return DataPackets.decode(r.data(), P);
    }

    @Test
    void emailIsStoredWithTheTimeOfReceipt() throws Exception {
        TestPackets.Mail m = TestPackets.mail();
        assertEquals(0, m.packet().time());
        assertEquals(Status.SUCCESS, s.store(m.packet(), T0));
        assertEquals(Status.DUPLICATE, s.store(m.packet(), T0 + 1));
        EmailPacket back = (EmailPacket) data(s.retrieve(DataPacket.TYPE_EMAIL, m.key()));
        assertEquals(T0, back.time());
        back.verifyKey();
        assertEquals(Status.NO_DATA, s.retrieve(DataPacket.TYPE_EMAIL, Bytes32.random(R)).status());
    }

    @Test
    void replicaKeepsItsTimeButNotAFutureOne() throws Exception {
        TestPackets.Mail a = TestPackets.mail();
        TestPackets.Mail b = TestPackets.mail();
        TestPackets.Mail c = TestPackets.mail();
        long now = T0 + 50 * DAY;
        assertEquals(Status.SUCCESS, s.store(a.packet().withTime(T0), now));
        assertEquals(Status.SUCCESS, s.store(b.packet().withTime(now + DAY), now));
        assertEquals(Status.INVALID_PACKET, s.store(c.packet().withTime(now - 100 * DAY), now), "already expired");
        assertEquals(T0, ((EmailPacket) data(s.retrieve(DataPacket.TYPE_EMAIL, a.key()))).time());
        assertEquals(now, ((EmailPacket) data(s.retrieve(DataPacket.TYPE_EMAIL, b.key()))).time());
    }

    @Test
    void tamperedEmailGetsStatus3() throws Exception {
        TestPackets.Mail m = TestPackets.mail();
        byte[] raw = m.packet().encode();
        raw[raw.length - 1] ^= 1;
        assertEquals(Status.INVALID_PACKET, s.store(EmailPacket.decode(raw, P), T0));
    }

    @Test
    void deleteEmailNeedsTheRightDa() throws Exception {
        TestPackets.Mail m = TestPackets.mail();
        s.store(m.packet(), T0);
        assertEquals(Status.INVALID_PACKET, s.deleteEmail(m.key(), Bytes32.random(R), T0));
        assertEquals(Status.NO_DATA, s.deletionQuery(m.key()).status());
        assertEquals(Status.SUCCESS, s.deleteEmail(m.key(), m.da(), T0 + 5));
        assertEquals(Status.NO_DATA, s.retrieve(DataPacket.TYPE_EMAIL, m.key()).status());
        DeletionInfo t = (DeletionInfo) data(s.deletionQuery(m.key()));
        assertEquals(List.of(new DeletionInfo.Entry(m.key(), m.da(), T0 + 5)), t.entries());
        assertEquals(Status.SUCCESS, s.deleteEmail(m.key(), m.da(), T0 + 6), "already deleted");
        assertEquals(Status.DUPLICATE, s.store(m.packet(), T0 + 7), "a deleted key is not stored again");
        assertEquals(Status.NO_DATA, s.deleteEmail(Bytes32.random(R), m.da(), T0));
    }

    @Test
    void indexEntries() throws Exception {
        Bytes32 mbx = Bytes32.random(R);
        TestPackets.Mail m = TestPackets.mail();
        assertEquals(Status.SUCCESS, s.store(m.entry(mbx), T0));
        assertEquals(Status.DUPLICATE, s.store(m.entry(mbx), T0));
        IndexPacket back = (IndexPacket) data(s.retrieve(DataPacket.TYPE_INDEX, mbx));
        assertEquals(List.of(new IndexPacket.Entry(m.key(), m.packet().dv(), T0, ProofOfWork.NONE)), back.entries());
        assertEquals(Status.NO_DATA, s.retrieve(DataPacket.TYPE_INDEX, Bytes32.random(R)).status());
    }

    @Test
    void indexReturnsTheOldestHundred() throws Exception {
        Bytes32 mbx = Bytes32.random(R);
        for (int i = 0; i < 150; i++) {
            Bytes32 key = Bytes32.random(R);
            s.store(IndexPacket.forStore(mbx, key, Bytes32.random(R), ProofOfWork.NONE), T0 + 150 - i);
        }
        List<IndexPacket.Entry> e = ((IndexPacket) data(s.retrieve(DataPacket.TYPE_INDEX, mbx))).entries();
        assertEquals(100, e.size());
        assertEquals(T0 + 1, e.get(0).time());
        assertEquals(T0 + 100, e.get(99).time());
    }

    @Test
    void proofOfWorkIsChecked() {
        Bytes32 mbx = Bytes32.random(R);
        Bytes32 key = Bytes32.random(R);
        ProofOfWork bad = new ProofOfWork(ProofOfWork.ALG_HASHCASH, 8, 0);
        while (bad.verify(mbx, key)) {
            bad = new ProofOfWork(ProofOfWork.ALG_HASHCASH, 8, bad.nonce() + 1);
        }
        assertEquals(Status.INVALID_POW, s.store(IndexPacket.forStore(mbx, key, Bytes32.random(R), bad), T0));
        LocalStorage floored = new LocalStorage(new MemoryPacketStore(), config.withPowFloor(4));
        assertEquals(Status.INSUFFICIENT_POW,
                floored.store(IndexPacket.forStore(mbx, key, Bytes32.random(R), ProofOfWork.NONE), T0));
        ProofOfWork good = ProofOfWork.compute(mbx, key, 4);
        assertEquals(Status.SUCCESS, floored.store(IndexPacket.forStore(mbx, key, Bytes32.random(R), good), T0));
    }

    @Test
    void mailboxLimitGivesStatus6() {
        LocalStorage small = new LocalStorage(new MemoryPacketStore(), config.withLimits(2, 10, 10, 10));
        Bytes32 mbx = Bytes32.random(R);
        for (int i = 0; i < 2; i++) {
            assertEquals(Status.SUCCESS, small.store(TestPackets.mail().entry(mbx), T0));
        }
        assertEquals(Status.NO_SPACE, small.store(TestPackets.mail().entry(mbx), T0));
    }

    @Test
    void indexDeletion() throws Exception {
        Bytes32 mbx = Bytes32.random(R);
        TestPackets.Mail a = TestPackets.mail();
        TestPackets.Mail b = TestPackets.mail();
        s.store(a.entry(mbx), T0);
        s.store(b.entry(mbx), T0);
        assertEquals(Status.INVALID_PACKET,
                s.deleteIndexEntries(mbx, List.of(new IndexDeleteRequest.Item(a.key(), b.da())), T0));
        assertEquals(Status.SUCCESS,
                s.deleteIndexEntries(mbx, List.of(new IndexDeleteRequest.Item(a.key(), a.da())), T0));
        assertEquals(1, ((IndexPacket) data(s.retrieve(DataPacket.TYPE_INDEX, mbx))).entries().size());
        assertEquals(Status.NO_DATA, s.deleteIndexEntries(Bytes32.random(R),
                List.of(new IndexDeleteRequest.Item(Bytes32.random(R), a.da())), T0));
        assertEquals(Status.DUPLICATE, s.store(a.entry(mbx), T0), "deleted entries are not stored again");
        assertEquals(Status.SUCCESS,
                s.deleteIndexEntries(mbx, List.of(new IndexDeleteRequest.Item(b.key(), b.da())), T0));
        assertEquals(Status.NO_DATA, s.retrieve(DataPacket.TYPE_INDEX, mbx).status());
    }

    @Test
    void newerBundleReplacesOlder() throws Exception {
        CompositeSignature.PrivateKey id = CompositeSignature.generate(R);
        KeyBundle old = TestPackets.bundle(id, T0);
        KeyBundle neu = TestPackets.bundle(id, T0 + DAY);
        long now = T0 + DAY;
        assertEquals(Status.SUCCESS, s.store(old, now));
        assertEquals(Status.SUCCESS, s.store(neu, now));
        assertEquals(Status.DUPLICATE, s.store(old, now));
        assertEquals(Status.DUPLICATE, s.store(neu, now));
        assertArrayEquals(neu.encode(), data(s.retrieve(DataPacket.TYPE_BUNDLE, neu.bkey())).encode());
        KeyBundle future = TestPackets.bundle(id, now + 2 * DAY);
        assertEquals(Status.INVALID_PACKET, s.store(future, now), "FROM more than a day ahead");
    }

    @Test
    void everythingExpiresAfterRetention() {
        TestPackets.Mail m = TestPackets.mail();
        TestPackets.Mail d = TestPackets.mail();
        Bytes32 mbx = Bytes32.random(R);
        KeyBundle b = TestPackets.bundle(CompositeSignature.generate(R), T0);
        s.store(m.packet(), T0);
        s.store(m.entry(mbx), T0);
        s.store(b, T0);
        s.store(d.packet(), T0);
        s.deleteEmail(d.key(), d.da(), T0 + DAY);
        assertArrayEquals(new int[] {1, 1, 1, 1}, s.counts());
        assertEquals(0, s.expire(T0 + 100 * DAY - 1));
        assertEquals(2, s.expire(T0 + 100 * DAY));
        assertEquals(1, s.expire(T0 + 101 * DAY), "the deletion record, 100 days after the deletion");
        assertEquals(1, s.expire(T0 + 130 * DAY), "the bundle, 100 days after UNTIL");
        assertArrayEquals(new int[] {0, 0, 0, 0}, s.counts());
    }

    @Test
    void deletionLearntFromAnotherNode() throws Exception {
        TestPackets.Mail m = TestPackets.mail();
        Bytes32 mbx = Bytes32.random(R);
        s.store(m.packet(), T0);
        s.store(m.entry(mbx), T0);
        assertFalse(s.applyDeletion(new DeletionInfo.Entry(m.key(), Bytes32.random(R), T0), T0 + 1));
        assertTrue(s.applyDeletion(new DeletionInfo.Entry(m.key(), m.da(), T0 + 1), T0 + 2));
        assertArrayEquals(new int[] {0, 0, 0, 1}, s.counts());
        assertEquals(T0 + 1, ((DeletionInfo) data(s.deletionQuery(m.key()))).entries().get(0).time());
    }

    static class Memory extends LocalStorageTest {
        @Override
        PacketStore newStore() {
            return new MemoryPacketStore();
        }
    }
}
