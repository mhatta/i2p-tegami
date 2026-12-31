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
import java.util.stream.Collectors;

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
import i2p.tegami.protocol.data.Succession;
import i2p.tegami.protocol.data.SuccessionPart;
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
 * <li>What is held is not made worse by a second store, but it can be made
 * better: an Index entry with the same {@code KEY} and {@code DV} takes over
 * more work, and a {@code TIME} more than a day later. Anyone who sees an
 * Email packet could otherwise store its entry first, without work or about
 * to expire, and the sender would take status 7 for success. Entries with
 * the same {@code KEY} and another {@code DV} are kept side by side.</li>
 * <li>A deleted item is not stored again: a store of it gets status 7, as if
 * it were held. A deletion record counts only for items whose {@code DV} its
 * {@code DA} matches: anyone can have an entry of their own, with a foreign
 * {@code KEY}, deleted.</li>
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

    /** How much later a second {@code TIME} has to be to replace the first; replicas differ by less. */
    static final long BETTER_TIME_MILLIS = 86_400_000L;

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

    /** {@code S}: stores an E, an I with one entry, a B or a C. */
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
        if (data instanceof SuccessionPart p) {
            return storeSuccessionPart(p, now);
        }
        return Status.INVALID_PACKET;
    }

    /** The stored time for a received {@code TIME}, or -1 if its retention is over. */
    private long admitTime(long time, long now) {
        long t = time == 0 || time > now ? now : time;
        return t + retention <= now ? -1 : t;
    }

    private Status storeEmail(EmailPacket e, long now) {
        if (!e.pow().verifyEmail(e.key())) {
            return Status.INVALID_POW;
        }
        if (e.pow().difficulty() < config.powFloor()) {
            return Status.INSUFFICIENT_POW;
        }
        try {
            e.verifyKey();
        } catch (InvalidPacketException ex) {
            return Status.INVALID_PACKET;
        }
        long t = admitTime(e.time(), now);
        if (t < 0) {
            return Status.INVALID_PACKET;
        }
        if (deleted(e.key(), e.dv())) {
            return Status.DUPLICATE;
        }
        PacketStore.EmailMeta held = store.emailMeta(e.key());
        if (held != null) {
            if (t - held.time() <= BETTER_TIME_MILLIS) {
                return Status.DUPLICATE;
            }
            store.putEmail(e.withTime(t)); // KEY covers all but the time and the work
            return Status.SUCCESS;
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
        if (deleted(e.key(), e.dv())) {
            return Status.DUPLICATE;
        }
        List<IndexPacket.Entry> entries = store.index(mbx);
        List<IndexPacket.Entry> updated = new ArrayList<>(entries);
        for (int i = 0; i < updated.size(); i++) {
            IndexPacket.Entry x = updated.get(i);
            if (x.key().equals(e.key()) && x.dv().equals(e.dv())) {
                boolean work = e.pow().difficulty() > x.pow().difficulty();
                boolean later = t - x.time() > BETTER_TIME_MILLIS;
                if (!work && !later) {
                    return Status.DUPLICATE;
                }
                updated.set(i, new IndexPacket.Entry(e.key(), e.dv(), later ? t : x.time(), work ? e.pow() : x.pow()));
                store.putIndex(mbx, updated);
                return Status.SUCCESS;
            }
        }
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
        // before the signatures: it costs a hundredth of them
        if (!b.work().verifyBundle(b.bkey(), b.from())) {
            return Status.INVALID_POW;
        }
        if (b.work().difficulty() < config.bundlePow()) {
            return Status.INSUFFICIENT_POW;
        }
        try {
            b.verifyForStorage(b.bkey(), now);
        } catch (InvalidPacketException ex) {
            return Status.INVALID_PACKET;
        }
        if (b.until() <= now) {
            return Status.INVALID_PACKET;
        }
        PacketStore.SuccessionMeta s = store.successionMeta(b.bkey());
        if (b.isReplaced()) {
            if (s == null || !s.hash().equals(b.succession())) {
                // not known to be the owner's: whoever stores it has to store the certificate first
                return Status.NO_DATA;
            }
            try {
                b.verifyWith(store.succession(b.bkey()));
            } catch (InvalidPacketException ex) {
                return Status.INVALID_PACKET;
            }
        } else if (s != null) {
            return Status.INVALID_PACKET; // signed with a key that was replaced, perhaps because it was stolen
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

    /** The parts of a certificate that is not complete yet; each fits its hash, but nobody vouches for the whole. */
    private static final class Incomplete {
        final SuccessionPart[] parts = new SuccessionPart[Succession.PARTS];
        final Bytes32 bkey;
        final long since;

        Incomplete(Bytes32 bkey, long since) {
            this.bkey = bkey;
            this.since = since;
        }

        boolean complete() {
            for (SuccessionPart p : parts) {
                if (p == null) {
                    return false;
                }
            }
            return true;
        }
    }

    /** By {@code HC}, the oldest first. In memory only: whoever stores a certificate sends all parts at once. */
    private final java.util.Map<Bytes32, Incomplete> incomplete = new java.util.LinkedHashMap<>();
    static final int MAX_INCOMPLETE = 256;
    static final int MAX_INCOMPLETE_EACH = 8;
    static final long INCOMPLETE_MILLIS = 600_000L;

    private Status storeSuccessionPart(SuccessionPart p, long now) {
        if (!p.work().verifyBundle(p.bkey(), p.since())) {
            return Status.INVALID_POW;
        }
        if (p.work().difficulty() < config.bundlePow()) {
            return Status.INSUFFICIENT_POW;
        }
        if (p.since() > now + Protocol.BUNDLE_MAX_FUTURE.toMillis()) {
            return Status.INVALID_PACKET;
        }
        PacketStore.SuccessionMeta held = store.successionMeta(p.bkey());
        if (held != null && held.hash().equals(p.hash())) {
            if (now - held.stored() > BETTER_TIME_MILLIS / 2) { // its owner stores it every day
                store.putSuccession(p.bkey(), store.succession(p.bkey()), held.work(), now);
            }
            return Status.DUPLICATE;
        }
        if (held != null && p.since() <= held.since()) {
            return Status.DUPLICATE;
        }
        if (held == null && store.successionKeys().size() >= config.maxSuccessions()) {
            return Status.NO_SPACE;
        }
        incomplete.values().removeIf(i -> now - i.since >= INCOMPLETE_MILLIS);
        Incomplete i = incomplete.get(p.hash());
        if (i == null) {
            // one proof of work does for any number of made-up certificates of an address: they push out each other only
            List<Bytes32> same = incomplete.entrySet().stream().filter(e -> e.getValue().bkey.equals(p.bkey()))
                    .map(java.util.Map.Entry::getKey).collect(Collectors.toList());
            if (same.size() >= MAX_INCOMPLETE_EACH) {
                incomplete.remove(same.get(0));
            }
            if (incomplete.size() >= MAX_INCOMPLETE) {
                incomplete.remove(incomplete.keySet().iterator().next());
            }
            i = new Incomplete(p.bkey(), now);
            incomplete.put(p.hash(), i);
        }
        i.parts[p.part()] = p;
        if (!i.complete()) {
            return Status.SUCCESS;
        }
        incomplete.remove(p.hash());
        Succession s;
        try {
            s = Succession.join(List.of(i.parts));
            Bytes32 ah = Bytes32.of(s.address().hash());
            if (!KeyBundle.bkey(ah.bytes()).equals(p.bkey())) {
                return Status.INVALID_PACKET;
            }
            s.verifyFor(ah);
        } catch (i2p.tegami.protocol.MalformedPacketException | InvalidPacketException e) {
            return Status.INVALID_PACKET;
        }
        store.putSuccession(p.bkey(), s, p.work(), now);
        store.removeBundle(p.bkey()); // whatever bundle there is, it is of a key before this one
        return Status.SUCCESS;
    }

    /** The part {@code part} of the certificate {@code hc}, or {@code null}; also while others are missing, since it fits {@code hc}. */
    synchronized SuccessionPart successionPart(Bytes32 bkey, Bytes32 hc, int part) {
        PacketStore.SuccessionMeta m = store.successionMeta(bkey);
        if (m != null && m.hash().equals(hc)) {
            return store.succession(bkey).parts().get(part).withWork(m.work());
        }
        Incomplete i = incomplete.get(hc);
        SuccessionPart p = i == null ? null : i.parts[part];
        return p == null || !p.bkey().equals(bkey) ? null : p;
    }

    /** All parts of the certificate for {@code bkey}, with their work; none if there is no certificate. */
    synchronized List<SuccessionPart> successionParts(Bytes32 bkey) {
        PacketStore.SuccessionMeta m = store.successionMeta(bkey);
        return m == null ? List.of() : store.succession(bkey).parts().stream().map(p -> p.withWork(m.work())).collect(Collectors.toList());
    }

    synchronized List<Bytes32> successionKeys() {
        return store.successionKeys();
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
            case DataPacket.TYPE_SUCCESSION: {
                SuccessionPart p = minPow >= Succession.PARTS ? null : successionPart(key, after.key(), minPow);
                return p == null ? Reply.of(Status.NO_DATA) : Reply.of(p);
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
            return deleted(key, EmailPacket.dvOf(da)) ? Status.SUCCESS : Status.NO_DATA;
        }
        if (!EmailPacket.dvOf(da).constantTimeEquals(m.dv())) {
            return Status.INVALID_PACKET;
        }
        store.removeEmail(key);
        record(key, da, now, true);
        return Status.SUCCESS;
    }

    /** {@code X}: deletes Index entries whose {@code DV} matches {@code H(DA)} (spec 8.2). */
    public synchronized Status deleteIndexEntries(Bytes32 mbx, List<IndexDeleteRequest.Item> items, long now) {
        List<IndexPacket.Entry> entries = new ArrayList<>(store.index(mbx));
        boolean any = false;
        boolean wrong = false;
        for (IndexDeleteRequest.Item item : items) {
            Bytes32 dv = EmailPacket.dvOf(item.da());
            if (entries.removeIf(e -> e.key().equals(item.key()) && dv.constantTimeEquals(e.dv()))) {
                record(item.key(), item.da(), now, holds(item.key(), dv));
                any = true;
            } else if (deleted(item.key(), dv)) {
                any = true;
            } else {
                wrong |= entries.stream().anyMatch(e -> e.key().equals(item.key()));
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
        boolean proven = holds(d.key(), dv);
        boolean matched = proven;
        if (proven) {
            store.removeEmail(d.key());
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
            if (t + retention > now) {
                record(d.key(), d.da(), t, proven);
            }
        }
        return matched;
    }

    /** Whether the Email packet {@code key} is held with this {@code DV}; {@code KEY} covers it, so it is the real one. */
    private boolean holds(Bytes32 key, Bytes32 dv) {
        PacketStore.EmailMeta m = store.emailMeta(key);
        return m != null && dv.constantTimeEquals(m.dv());
    }

    /** Whether there is a deletion record for {@code key} that belongs to an item with this {@code DV}. */
    private boolean deleted(Bytes32 key, Bytes32 dv) {
        DeletionInfo.Entry d = store.deletion(key);
        return d != null && EmailPacket.dvOf(d.da()).constantTimeEquals(dv);
    }

    /**
     * Remembers a deletion. There is one record per {@code KEY}; one that is
     * {@code proven} by the Email packet replaces one of another {@code DA},
     * which came from a made-up Index entry.
     */
    private void record(Bytes32 key, Bytes32 da, long time, boolean proven) {
        DeletionInfo.Entry old = store.deletion(key);
        if (old != null) {
            if (proven && !old.da().equals(da)) {
                store.putDeletion(new DeletionInfo.Entry(key, da, time));
            }
            return;
        }
        // Over the limit the item is still deleted, only not remembered.
        if (store.deletionKeys().size() < config.maxDeletions()) {
            store.putDeletion(new DeletionInfo.Entry(key, da, time));
        }
    }

    /**
     * Removes what has been kept for {@code RETENTION} (spec 7.7): Email packets
     * and Index entries from their {@code TIME}, deletion records from the
     * deletion time, key bundles at {@code UNTIL}, since
     * nobody may use them after that (spec 4.3), and certificates
     * {@code CERT_RETENTION} after they were last stored.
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
            if (store.bundleMeta(k).until() <= now) {
                store.removeBundle(k);
                n++;
            }
        }
        for (Bytes32 k : store.successionKeys()) {
            if (store.successionMeta(k).stored() + Protocol.CERT_RETENTION.toMillis() <= now) {
                store.removeSuccession(k);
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
