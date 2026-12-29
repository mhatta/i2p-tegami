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
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.ProofOfWork;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.comm.IndexDeleteRequest;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.DataPackets;
import i2p.tegami.protocol.data.DeletionInfo;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.IndexCursor;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.transport.Reply;

/** Storage-node rules (spec 4.3, 7.1, 7.3, 7.7, 8.2), run against each {@link PacketStore}. */
abstract class LocalStorageTest {
    /** Without a floor, so that a test does work only where it matters. */
    DhtConfig config = DhtConfig.DEFAULT.withPowFloor(0);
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
    void anEmailNeedsWorkOfItsOwn() throws Exception {
        LocalStorage floored = new LocalStorage(newStore(), DhtConfig.DEFAULT);
        EmailPacket e = TestPackets.mail().packet();
        assertEquals(Status.INSUFFICIENT_POW, floored.store(e.withPow(ProofOfWork.NONE), T0));
        assertEquals(Status.INSUFFICIENT_POW, floored.store(e.withWork(4), T0));
        ProofOfWork foreign = TestPackets.mail().packet().pow();
        assertEquals(Status.INVALID_POW, floored.store(e.withPow(new ProofOfWork(1, 64, foreign.nonce())), T0));
        assertEquals(Status.SUCCESS, floored.store(e, T0));
        assertEquals(e.pow(), ((EmailPacket) data(floored.retrieve(DataPacket.TYPE_EMAIL, e.key()))).pow());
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
        assertEquals(List.of(new IndexPacket.Entry(m.key(), m.packet().dv(), T0,
                ProofOfWork.compute(mbx, m.key(), Protocol.POW_FLOOR))), back.entries());
        assertEquals(Status.NO_DATA, s.retrieve(DataPacket.TYPE_INDEX, Bytes32.random(R)).status());
    }

    /** N1 of the December 2026 audit. */
    @Test
    void aWorseEntryDoesNotKeepOutABetterOne() throws Exception {
        Bytes32 mbx = Bytes32.random(R);
        TestPackets.Mail m = TestPackets.mail();
        long now = T0 + 99 * DAY;
        IndexPacket old = new IndexPacket(mbx, List.of(new IndexPacket.Entry(m.key(), m.packet().dv(), T0,
                ProofOfWork.NONE)));
        assertEquals(Status.SUCCESS, s.store(old, now));
        ProofOfWork w = ProofOfWork.compute(mbx, m.key(), 4);
        assertEquals(Status.SUCCESS, s.store(IndexPacket.forStore(mbx, m.key(), m.packet().dv(), w), now));
        assertEquals(List.of(new IndexPacket.Entry(m.key(), m.packet().dv(), now, w)), s.indexEntries(mbx));
        assertEquals(Status.DUPLICATE, s.store(old, now), "nor does it replace it");
        assertEquals(Status.DUPLICATE, s.store(IndexPacket.forStore(mbx, m.key(), m.packet().dv(), w), now + DAY), "a replica's small difference in time");
        assertEquals(1, s.counts()[1]);
        // the same for the Email packet, whose KEY covers everything but the time
        assertEquals(Status.SUCCESS, s.store(m.packet().withTime(T0), now));
        assertEquals(Status.SUCCESS, s.store(m.packet(), now));
        assertEquals(Status.DUPLICATE, s.store(m.packet().withTime(T0), now));
        assertEquals(now, ((EmailPacket) data(s.retrieve(DataPacket.TYPE_EMAIL, m.key()))).time());
    }

    /** N1: an entry with a made-up DV stands beside the real one, which its owner can still delete. */
    @Test
    void aForeignDvStandsAside() throws Exception {
        Bytes32 mbx = Bytes32.random(R);
        TestPackets.Mail m = TestPackets.mail();
        Bytes32 dv = Bytes32.random(R);
        assertEquals(Status.SUCCESS, s.store(IndexPacket.forStore(mbx, m.key(), dv, ProofOfWork.NONE), T0));
        assertEquals(Status.SUCCESS, s.store(m.entry(mbx), T0));
        assertEquals(Status.SUCCESS, s.deleteIndexEntries(mbx, List.of(new IndexDeleteRequest.Item(m.key(), m.da())),
                T0));
        assertEquals(List.of(dv), s.indexEntries(mbx).stream().map(IndexPacket.Entry::dv).toList());
    }

    /** N2 of the December 2026 audit. */
    @Test
    void aMadeUpDeletionCountsForNothing() throws Exception {
        Bytes32 mbx = Bytes32.random(R);
        TestPackets.Mail m = TestPackets.mail();
        Bytes32 da = Bytes32.random(R);
        s.store(IndexPacket.forStore(mbx, m.key(), EmailPacket.dvOf(da), ProofOfWork.NONE), T0);
        assertEquals(Status.SUCCESS, s.deleteIndexEntries(mbx, List.of(new IndexDeleteRequest.Item(m.key(), da)), T0));
        assertEquals(Status.SUCCESS, s.store(m.packet(), T0));
        assertEquals(Status.SUCCESS, s.store(m.entry(mbx), T0));
        assertEquals(Status.SUCCESS, s.deleteEmail(m.key(), m.da(), T0 + 1));
        DeletionInfo t = (DeletionInfo) data(s.deletionQuery(m.key()));
        assertEquals(List.of(new DeletionInfo.Entry(m.key(), m.da(), T0 + 1)), t.entries(), "the real one is kept");
        assertEquals(Status.DUPLICATE, s.store(m.packet(), T0 + 2));
    }

    @Test
    void indexIsReadNewestFirstAPageAtATime() throws Exception {
        Bytes32 mbx = Bytes32.random(R);
        for (int i = 0; i < 150; i++) {
            Bytes32 key = Bytes32.random(R);
            s.store(IndexPacket.forStore(mbx, key, Bytes32.random(R), ProofOfWork.NONE), T0 + 150 - i);
        }
        List<IndexPacket.Entry> e = ((IndexPacket) data(s.retrieve(DataPacket.TYPE_INDEX, mbx))).entries();
        assertEquals(100, e.size());
        assertEquals(T0 + 150, e.get(0).time());
        assertEquals(T0 + 51, e.get(99).time());
        List<IndexPacket.Entry> rest = ((IndexPacket) data(s.retrieve(DataPacket.TYPE_INDEX, mbx, 0,
                IndexCursor.after(e.get(99))))).entries();
        assertEquals(50, rest.size());
        assertEquals(T0 + 50, rest.get(0).time());
        assertEquals(T0 + 1, rest.get(49).time());
        assertEquals(Status.NO_DATA, s.retrieve(DataPacket.TYPE_INDEX, mbx, 0, IndexCursor.after(rest.get(49)))
                .status());
    }

    @Test
    void oldEntriesDoNotHideNewOnes() throws Exception {
        // H1 of the M6 audit: a hundred entries with old times and no work
        Bytes32 mbx = Bytes32.random(R);
        for (int i = 0; i < 100; i++) {
            s.store(IndexPacket.forStore(mbx, Bytes32.random(R), Bytes32.random(R), ProofOfWork.NONE),
                    T0 - 86_400_000L * 90);
        }
        Bytes32 key = Bytes32.random(R);
        ProofOfWork pow = ProofOfWork.compute(mbx, key, 4);
        assertEquals(Status.SUCCESS, s.store(IndexPacket.forStore(mbx, key, Bytes32.random(R), pow), T0));
        List<IndexPacket.Entry> e = ((IndexPacket) data(s.retrieve(DataPacket.TYPE_INDEX, mbx))).entries();
        assertEquals(key, e.get(0).key(), "the new entry comes first");
        e = ((IndexPacket) data(s.retrieve(DataPacket.TYPE_INDEX, mbx, 4, IndexCursor.START))).entries();
        assertEquals(List.of(key), e.stream().map(IndexPacket.Entry::key).toList(), "only entries with the work asked for");
    }

    @Test
    void aFullMailboxDropsItsWeakestEntryForOneWithMoreWork() throws Exception {
        s = new LocalStorage(newStore(), DhtConfig.DEFAULT.withPowFloor(0).withLimits(3, 100_000, 100_000, 1_000_000));
        Bytes32 mbx = Bytes32.random(R);
        for (int i = 0; i < 3; i++) {
            s.store(IndexPacket.forStore(mbx, Bytes32.random(R), Bytes32.random(R), ProofOfWork.NONE), T0 + i);
        }
        assertEquals(Status.NO_SPACE, s.store(IndexPacket.forStore(mbx, Bytes32.random(R), Bytes32.random(R),
                ProofOfWork.NONE), T0 + 5), "no more work than the weakest: refused");
        Bytes32 key = Bytes32.random(R);
        assertEquals(Status.SUCCESS, s.store(IndexPacket.forStore(mbx, key, Bytes32.random(R),
                ProofOfWork.compute(mbx, key, 2)), T0 + 6));
        List<IndexPacket.Entry> e = ((IndexPacket) data(s.retrieve(DataPacket.TYPE_INDEX, mbx))).entries();
        assertEquals(3, e.size());
        assertEquals(key, e.get(0).key());
        assertEquals(T0 + 1, e.get(2).time(), "the oldest of the weakest went");
    }

    @Test
    void allMailboxesTogetherHaveALimit() throws Exception {
        // H2 of the M6 audit: made-up mailboxes cannot fill the disk
        s = new LocalStorage(newStore(), DhtConfig.DEFAULT.withPowFloor(0).withLimits(10, 2, 100_000, 1_000_000)); // 4 entries in all
        for (int i = 0; i < 4; i++) {
            assertEquals(Status.SUCCESS, s.store(IndexPacket.forStore(Bytes32.random(R), Bytes32.random(R),
                    Bytes32.random(R), ProofOfWork.NONE), T0));
        }
        assertEquals(Status.NO_SPACE, s.store(IndexPacket.forStore(Bytes32.random(R), Bytes32.random(R),
                Bytes32.random(R), ProofOfWork.NONE), T0));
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

    /** Bundles of made-up identities would fill a node until it takes no new user's (audit before 0.4.0). */
    @Test
    void bundlesNeedWork() {
        LocalStorage floored = new LocalStorage(new MemoryPacketStore(), DhtConfig.DEFAULT);
        KeyBundle b = TestPackets.bundle(CompositeSignature.generate(R), T0).withWork(0);
        assertEquals(Status.INSUFFICIENT_POW, floored.store(b, T0));
        assertEquals(Status.INSUFFICIENT_POW, floored.store(b.withWork(Protocol.POW_FLOOR), T0));
        KeyBundle later = TestPackets.bundle(CompositeSignature.generate(R), T0);
        assertEquals(Status.SUCCESS, floored.store(later, T0));
        // the work of one bundle does not serve for another
        byte[] enc = b.encode();
        System.arraycopy(later.work().encode(), 0, enc, enc.length - 10, 10);
        assertEquals(Status.INVALID_POW, floored.store(assertDoesNotThrow(() -> KeyBundle.decode(enc)), T0));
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
        assertEquals(0, s.expire(T0 + 30 * DAY - 1));
        assertEquals(1, s.expire(T0 + 30 * DAY), "the bundle, at UNTIL");
        assertEquals(Status.INVALID_PACKET, s.store(b, T0 + 30 * DAY));
        assertEquals(0, s.expire(T0 + 100 * DAY - 1));
        assertEquals(2, s.expire(T0 + 100 * DAY));
        assertEquals(1, s.expire(T0 + 101 * DAY), "the deletion record, 100 days after the deletion");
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

    /** A certificate takes the place of whatever bundle there is, and after it only the new key counts. */
    @Test
    void afterACertificateTheOldKeyIsRefused() {
        TestPackets.Replaced id = new TestPackets.Replaced(T0 + DAY);
        long now = T0 + DAY;
        Bytes32 bkey = id.before(T0).bkey();
        assertEquals(Status.SUCCESS, s.store(id.before(T0), T0));
        assertEquals(Status.NO_DATA, s.store(id.after(now), now), "nobody has shown that this is the owner's key");
        var parts = TestPackets.parts(id.certificate);
        assertEquals(Status.INVALID_POW, s.store(parts.get(0).withWork(new ProofOfWork(1, 18, 1)), now));
        assertEquals(Status.SUCCESS, s.store(parts.get(2), now));
        assertEquals(Status.SUCCESS, s.store(parts.get(0), now));
        assertEquals(parts.get(2).encode().length, s.successionPart(bkey, id.certificate.hash(), 2).encode().length);
        assertEquals(Status.SUCCESS, s.retrieve(DataPacket.TYPE_BUNDLE, bkey).status(), "not complete yet");
        assertEquals(Status.SUCCESS, s.store(parts.get(1), now));
        assertEquals(Status.NO_DATA, s.retrieve(DataPacket.TYPE_BUNDLE, bkey).status());
        assertEquals(Status.INVALID_PACKET, s.store(id.before(now + 5), now), "the thief has the old key only");
        assertEquals(Status.SUCCESS, s.store(id.after(now), now));
        assertEquals(Status.DUPLICATE, s.store(parts.get(1), now));

        // a later one takes its place; an earlier one, or one from the future, does not
        CompositeSignature.PrivateKey third = CompositeSignature.generate(R);
        for (var p : TestPackets.parts(id.certificate(third.publicKey(), now - 1))) {
            assertEquals(Status.DUPLICATE, s.store(p, now));
        }
        for (var p : TestPackets.parts(id.certificate(third.publicKey(), now + 2 * DAY))) {
            assertEquals(Status.INVALID_PACKET, s.store(p, now));
        }
        for (var p : TestPackets.parts(id.certificate(third.publicKey(), now + 1))) {
            assertEquals(Status.SUCCESS, s.store(p, now));
        }
        assertEquals(Status.NO_DATA, s.store(id.after(now + 9), now));
        // it outlives the bundles, but not for ever
        s.expire(now + 399 * DAY);
        assertEquals(1, s.successionKeys().size());
        assertEquals(Status.INVALID_PACKET, s.store(id.before(now + 399 * DAY), now + 399 * DAY));
        s.expire(now + 400 * DAY);
        assertEquals(0, s.successionKeys().size());
    }

    @Test
    void aCertificateMadeByAnotherIsRefused() {
        TestPackets.Replaced id = new TestPackets.Replaced(T0);
        Bytes32 bkey = id.before(T0).bkey();
        byte[] enc = id.certificate.encode();
        enc[enc.length - 1] ^= 1;
        var forged = assertDoesNotThrow(() -> i2p.tegami.protocol.data.Succession.decode(enc));
        Status last = null;
        for (var p : TestPackets.parts(forged)) {
            last = s.store(p, T0);
        }
        assertEquals(Status.INVALID_PACKET, last);
        assertEquals(0, s.successionKeys().size());
        assertEquals(Status.SUCCESS, s.store(id.before(T0), T0), "nothing has changed at " + bkey);
    }

    /** Parts that never become whole do not fill the memory, and do not stay. */
    /** One proof of work does for any number of made-up certificates of one address; they must not push out others. */
    @Test
    void certificatesOfOneAddressPushOutOnlyEachOther() {
        TestPackets.Replaced id = new TestPackets.Replaced(T0);
        TestPackets.Replaced bad = new TestPackets.Replaced(T0);
        List<i2p.tegami.protocol.data.SuccessionPart> parts = TestPackets.parts(id.certificate);
        LocalStorage s = new LocalStorage(new MemoryPacketStore(), DhtConfig.DEFAULT.withPowFloor(0));
        assertEquals(Status.SUCCESS, s.store(parts.get(0), T0));
        byte[] c = bad.certificate.encode();
        for (int i = 0; i < LocalStorage.MAX_INCOMPLETE + 10; i++) {
            c[c.length - 1 - i % 100]++;
            try {
                s.store(TestPackets.parts(i2p.tegami.protocol.data.Succession.decode(c)).get(0), T0);
            } catch (i2p.tegami.protocol.MalformedPacketException e) {
                throw new AssertionError(e);
            }
        }
        assertEquals(Status.SUCCESS, s.store(parts.get(1), T0));
        assertEquals(Status.SUCCESS, s.store(parts.get(2), T0));
        assertEquals(3, s.successionParts(parts.get(0).bkey()).size());
    }

    @Test
    void incompleteCertificatesAreForgotten() {
        TestPackets.Replaced id = new TestPackets.Replaced(T0);
        var parts = TestPackets.parts(id.certificate);
        s.store(parts.get(0), T0);
        s.store(parts.get(1), T0);
        s.store(TestPackets.parts(id.certificate(id.first.publicKey(), T0 + 1)).get(0), T0 + LocalStorage.INCOMPLETE_MILLIS);
        assertEquals(null, s.successionPart(parts.get(0).bkey(), id.certificate.hash(), 0));
        assertEquals(Status.SUCCESS, s.store(parts.get(2), T0 + LocalStorage.INCOMPLETE_MILLIS));
        assertEquals(0, s.successionKeys().size());
    }
}
