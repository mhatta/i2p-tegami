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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.InvalidPacketException;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.comm.IndexDeleteRequest;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.DeletionInfo;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.IndexCursor;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.transport.Reply;

/**
 * What a storage node does with {@code S}, {@code Q}, {@code Y}, {@code D}
 * and {@code X} (spec 7.1, 7.3, 4.3, 7.7, 8.2), and expiry.
 *
 * <p>Rules this class adds where the spec is silent (docs/milestones/m3.md):
 * <ul>
 * <li>{@code TIME}: 0 or a time in the future becomes the time of receipt;
 * an earlier time is kept, so that replication does not extend the
 * retention (spec 9.6). An item whose retention has already run out is
 * refused with status 3.</li>
 * <li>A deleted {@code KEY} is not stored again: a store of it gets status 7,
 * as if it were held.</li>
 * <li>{@code D} and {@code X} are answered: 0 if deleted now or before, 2 if
 * the key is unknown, 3 if a {@code DA} does not match.</li>
 * </ul>
 * All methods are synchronized.
 */
public final class LocalStorage {
    private final PacketStore store;
    private final DhtConfig config;
    private final long retention;

    public LocalStorage(PacketStore store, DhtConfig config) {
        this.store = store;
        this.config = config;
        this.retention = config.retention().toMillis();
    }

    /** Index entries held for all mailboxes, counted once and then kept up to date. */
    private long indexTotal = -1;

    private long indexTotal() {
        if (indexTotal < 0) {
            long n = 0;
            for (Bytes32 m : store.mailboxes()) {
                n += store.index(m).size();
            }
            indexTotal = n;
        }
        return indexTotal;
    }

    /** {@code S}: stores an E, an I with one entry, or a B. */
    public synchronized Status store(DataPacket data, long now) {
        if (data instanceof EmailPacket e) {
            return storeEmail(e, now);
        }
        if (data instanceof IndexPacket i && i.entries().size() == 1) {
            return storeIndexEntry(i.mailbox(), i.entries().get(0), now);
        }
        if (data instanceof KeyBundle b) {
            return storeBundle(b, now);
        }
        return Status.INVALID_PACKET;
    }

    /** The stored time for a received {@code TIME}, or -1 if its retention is over. */
    private long admitTime(long time, long now) {
        long t = time == 0 || time > now ? now : time;
        return t + retention <= now ? -1 : t;
    }

    private Status storeEmail(EmailPacket e, long now) {
        try {
            e.verifyKey();
        } catch (InvalidPacketException ex) {
            return Status.INVALID_PACKET;
        }
        long t = admitTime(e.time(), now);
        if (t < 0) {
            return Status.INVALID_PACKET;
        }
        if (store.emailMeta(e.key()) != null || store.deletion(e.key()) != null) {
            return Status.DUPLICATE;
        }
        if (store.emailKeys().size() >= config.maxEmails()) {
            return Status.NO_SPACE;
        }
        store.putEmail(e.withTime(t));
        return Status.SUCCESS;
    }

    private Status storeIndexEntry(Bytes32 mbx, IndexPacket.Entry e, long now) {
        if (!e.pow().verify(mbx, e.key())) {
            return Status.INVALID_POW;
        }
        if (e.pow().difficulty() < config.powFloor()) {
            return Status.INSUFFICIENT_POW;
        }
        long t = admitTime(e.time(), now);
        if (t < 0) {
            return Status.INVALID_PACKET;
        }
        List<IndexPacket.Entry> entries = store.index(mbx);
        for (IndexPacket.Entry x : entries) {
            if (x.key().equals(e.key())) {
                return Status.DUPLICATE;
            }
        }
        if (store.deletion(e.key()) != null) {
            return Status.DUPLICATE;
        }
        List<IndexPacket.Entry> updated = new ArrayList<>(entries);
        if (entries.size() >= config.maxIndexEntries()) {
            // full: make room by dropping the entry with the least work, the
            // oldest among those, if it has less work than the new one
            IndexPacket.Entry weakest = null;
            for (IndexPacket.Entry x : entries) {
                if (weakest == null || x.pow().difficulty() < weakest.pow().difficulty()
                        || x.pow().difficulty() == weakest.pow().difficulty() && x.time() < weakest.time()) {
                    weakest = x;
                }
            }
            if (weakest == null || weakest.pow().difficulty() >= e.pow().difficulty()) {
                return Status.NO_SPACE;
            }
            updated.remove(weakest);
            indexTotal--;
        } else if (indexTotal() >= config.maxIndexTotal()) {
            return Status.NO_SPACE;
        }
        updated.add(new IndexPacket.Entry(e.key(), e.dv(), t, e.pow()));
        store.putIndex(mbx, updated);
        indexTotal++;
        return Status.SUCCESS;
    }

    private Status storeBundle(KeyBundle b, long now) {
        try {
            b.verifyForStorage(b.bkey(), now);
        } catch (InvalidPacketException ex) {
            return Status.INVALID_PACKET;
        }
        if (b.until() + retention <= now) {
            return Status.INVALID_PACKET;
        }
        PacketStore.BundleMeta old = store.bundleMeta(b.bkey());
        if (old != null && b.from() <= old.from()) {
            return Status.DUPLICATE;
        }
        if (old == null && store.bundleKeys().size() >= config.maxBundles()) {
            return Status.NO_SPACE;
        }
        store.putBundle(b);
        return Status.SUCCESS;
    }

    /** {@code Q} for an E or a B, or the first page of an Index with no minimum. */
    public synchronized Reply retrieve(byte type, Bytes32 key) {
        return retrieve(type, key, 0, IndexCursor.START);
    }

    /**
     * {@code Q}: the stored packet, or status 2. For an Index, the newest
     * {@value Protocol#INDEX_RESPONSE_MAX} entries with at least
     * {@code minPow} that come after {@code after} (spec 7.3), so that a
     * reader can page through all of them, and entries with old times
     * cannot hide new ones.
     */
    public synchronized Reply retrieve(byte type, Bytes32 key, int minPow, IndexCursor after) {
        switch (type) {
            case DataPacket.TYPE_EMAIL: {
                EmailPacket e = store.email(key);
                return e == null ? Reply.of(Status.NO_DATA) : Reply.of(e);
            }
            case DataPacket.TYPE_INDEX: {
                List<IndexPacket.Entry> entries = indexPage(key, minPow, after);
                return entries.isEmpty() ? Reply.of(Status.NO_DATA) : Reply.of(new IndexPacket(key, entries));
            }
            case DataPacket.TYPE_BUNDLE: {
                KeyBundle b = store.bundle(key);
                return b == null ? Reply.of(Status.NO_DATA) : Reply.of(b);
            }
            default:
                return Reply.of(Status.INVALID_PACKET);
        }
    }

    /** {@code Y}: the deletion record for {@code key} as a T packet, or status 2. */
    public synchronized Reply deletionQuery(Bytes32 key) {
        DeletionInfo.Entry e = store.deletion(key);
        return e == null ? Reply.of(Status.NO_DATA) : Reply.of(new DeletionInfo(List.of(e)));
    }

    /** {@code D}: deletes an Email packet if {@code H(DA)} matches its {@code DV} (spec 8.2). */
    public synchronized Status deleteEmail(Bytes32 key, Bytes32 da, long now) {
        PacketStore.EmailMeta m = store.emailMeta(key);
        if (m == null) {
            return store.deletion(key) != null ? Status.SUCCESS : Status.NO_DATA;
        }
        if (!EmailPacket.dvOf(da).constantTimeEquals(m.dv())) {
            return Status.INVALID_PACKET;
        }
        store.removeEmail(key);
        record(key, da, now);
        return Status.SUCCESS;
    }

    /** {@code X}: deletes Index entries whose {@code DV} matches {@code H(DA)} (spec 8.2). */
    public synchronized Status deleteIndexEntries(Bytes32 mbx, List<IndexDeleteRequest.Item> items, long now) {
        List<IndexPacket.Entry> entries = new ArrayList<>(store.index(mbx));
        boolean any = false;
        boolean wrong = false;
        for (IndexDeleteRequest.Item item : items) {
            IndexPacket.Entry hit = null;
            for (IndexPacket.Entry e : entries) {
                if (e.key().equals(item.key())) {
                    hit = e;
                    break;
                }
            }
            if (hit == null) {
                any |= store.deletion(item.key()) != null;
            } else if (EmailPacket.dvOf(item.da()).constantTimeEquals(hit.dv())) {
                entries.remove(hit);
                record(item.key(), item.da(), now);
                any = true;
            } else {
                wrong = true;
            }
        }
        store.putIndex(mbx, entries);
        indexTotal = -1;
        return wrong ? Status.INVALID_PACKET : any ? Status.SUCCESS : Status.NO_DATA;
    }

    /**
     * Applies a deletion learnt from another node's T packet during
     * replication (spec 9.6): removes the Email packet and every Index entry
     * with this {@code KEY} whose {@code DV} matches {@code H(DA)}, and records
     * the deletion with its original time.
     *
     * @return whether the deletion matched something held here
     */
    public synchronized boolean applyDeletion(DeletionInfo.Entry d, long now) {
        Bytes32 dv = EmailPacket.dvOf(d.da());
        boolean matched = false;
        PacketStore.EmailMeta m = store.emailMeta(d.key());
        if (m != null && dv.constantTimeEquals(m.dv())) {
            store.removeEmail(d.key());
            matched = true;
        }
        for (Bytes32 mbx : store.mailboxes()) {
            List<IndexPacket.Entry> entries = new ArrayList<>(store.index(mbx));
            if (entries.removeIf(e -> e.key().equals(d.key()) && dv.constantTimeEquals(e.dv()))) {
                store.putIndex(mbx, entries);
                indexTotal = -1;
                matched = true;
            }
        }
        if (matched) {
            long t = Math.min(d.time(), now);
            if (store.deletion(d.key()) == null && t + retention > now) {
                putRecord(new DeletionInfo.Entry(d.key(), d.da(), t));
            }
        }
        return matched;
    }

    private void record(Bytes32 key, Bytes32 da, long now) {
        if (store.deletion(key) == null) {
            putRecord(new DeletionInfo.Entry(key, da, now));
        }
    }

    private void putRecord(DeletionInfo.Entry e) {
        // Over the limit the item is still deleted, only not remembered.
        if (store.deletionKeys().size() < config.maxDeletions()) {
            store.putDeletion(e);
        }
    }

    /**
     * Removes what has been kept for {@code RETENTION} (spec 7.7): Email packets
     * and Index entries from their {@code TIME}, deletion records from the
     * deletion time, and key bundles {@code RETENTION} after {@code UNTIL}
     * (spec 4.3).
     *
     * @return the number of items removed
     */
    public synchronized int expire(long now) {
        int n = 0;
        for (Bytes32 k : store.emailKeys()) {
            if (store.emailMeta(k).time() + retention <= now) {
                store.removeEmail(k);
                n++;
            }
        }
        for (Bytes32 mbx : store.mailboxes()) {
            List<IndexPacket.Entry> entries = new ArrayList<>(store.index(mbx));
            int before = entries.size();
            entries.removeIf(e -> e.time() + retention <= now);
            if (entries.size() != before) {
                store.putIndex(mbx, entries);
                indexTotal = -1;
                n += before - entries.size();
            }
        }
        for (Bytes32 k : store.bundleKeys()) {
            if (store.bundleMeta(k).until() + retention <= now) {
                store.removeBundle(k);
                n++;
            }
        }
        for (Bytes32 k : store.deletionKeys()) {
            if (store.deletion(k).time() + retention <= now) {
                store.removeDeletion(k);
                n++;
            }
        }
        return n;
    }

    synchronized EmailPacket email(Bytes32 key) {
        return store.email(key);
    }

    /** The entries a {@code Q} for this page of an Index answers with, newest first. */
    synchronized List<IndexPacket.Entry> indexPage(Bytes32 mbx, int minPow, IndexCursor after) {
        List<IndexPacket.Entry> entries = new ArrayList<>();
        for (IndexPacket.Entry e : store.index(mbx)) {
            if (e.pow().difficulty() >= minPow && after.admits(e)) {
                entries.add(e);
            }
        }
        entries.sort(IndexCursor::newestFirst);
        return entries.size() > Protocol.INDEX_RESPONSE_MAX
                ? new ArrayList<>(entries.subList(0, Protocol.INDEX_RESPONSE_MAX)) : entries;
    }

    synchronized List<IndexPacket.Entry> indexEntries(Bytes32 mbx) {
        return store.index(mbx);
    }

    synchronized KeyBundle bundle(Bytes32 bkey) {
        return store.bundle(bkey);
    }

    synchronized List<Bytes32> emailKeys() {
        return store.emailKeys();
    }

    synchronized List<Bytes32> mailboxes() {
        return store.mailboxes();
    }

    synchronized List<Bytes32> bundleKeys() {
        return store.bundleKeys();
    }

    /** Counts, for statistics and tests. */
    public synchronized int[] counts() {
        int entries = 0;
        for (Bytes32 mbx : store.mailboxes()) {
            entries += store.index(mbx).size();
        }
        return new int[] {store.emailKeys().size(), entries, store.bundleKeys().size(),
            store.deletionKeys().size()};
    }
}
