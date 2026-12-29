/*
 * Copyright (C) 2009  HungryHobo@mail.i2p
 * Copyright (C) 2026  Masayuki Hatta <mhatta@mhatta.org>
 *
 * This file is part of I2P-Tegami. It is derived from I2P-Bote.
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
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.comm.CommPacket;
import i2p.tegami.protocol.comm.DeletionQuery;
import i2p.tegami.protocol.comm.EmailDeleteRequest;
import i2p.tegami.protocol.comm.IndexDeleteRequest;
import i2p.tegami.protocol.comm.Response;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.protocol.comm.StoreRequest;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.DeletionInfo;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.SuccessionPart;
import i2p.tegami.transport.Scheduler;

/**
 * One replication pass (spec 9.6), derived from Bote's {@code ReplicateThread}.
 *
 * <p>For each item held, in turn: ask the {@code k} closest peers in the
 * routing table with {@code Y} whether it was deleted (E and Index entries).
 * If one answers with a {@code T} whose {@code DA} matches, delete it here
 * and send {@code D} or {@code X} to the peers that did not know. Otherwise
 * send {@code S} to them; a peer that holds the item answers 7, and the
 * {@code TIME} sent is the original one, so the retention is not extended.
 * Key bundles are only stored again.
 *
 * <p>Items are handled one after another with a pause in between, so that a
 * pass does not trip the receivers' rate limits. Bote sent one store request
 * at a time and waited five seconds after each.
 */
final class Replicator {
    private final DhtNode node;
    private final LocalStorage storage;
    private final RoutingTable table;
    private final Scheduler scheduler;
    private final DhtConfig config;
    private final ProtocolParams params;
    private int stored;
    private int deleted;

    Replicator(DhtNode node, LocalStorage storage, RoutingTable table, Scheduler scheduler, DhtConfig config,
            ProtocolParams params) {
        this.node = node;
        this.storage = storage;
        this.table = table;
        this.scheduler = scheduler;
        this.config = config;
        this.params = params;
    }

    /** Result of a pass: store requests sent, deletions learnt. */
    record Result(int stored, int deleted) {
    }

    CompletableFuture<Result> run() {
        Bytes32 self = node.localDestination().nodeId();
        return node.findClosest(self).thenCompose(ignored -> {
            CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
            for (Bytes32 key : storage.emailKeys()) {
                chain = chain.thenCompose(v -> email(key)).thenCompose(v -> pause());
            }
            for (Bytes32 mbx : storage.mailboxes()) {
                for (IndexPacket.Entry e : storage.indexEntries(mbx)) {
                    chain = chain.thenCompose(v -> indexEntry(mbx, e)).thenCompose(v -> pause());
                }
            }
            for (Bytes32 bkey : storage.bundleKeys()) {
                chain = chain.thenCompose(v -> bundle(bkey)).thenCompose(v -> pause());
            }
            // large, and seldom needed: once a day each, and whenever a node lacks one for a bundle
            long hour = scheduler.now() / 3_600_000L % 24;
            for (Bytes32 bkey : storage.successionKeys()) {
                if ((bkey.bytes()[0] & 0xFF) % 24 == hour) {
                    chain = chain.thenCompose(v -> succession(bkey, peers(bkey))).thenCompose(v -> pause());
                }
            }
            return chain.thenApply(v -> new Result(stored, deleted));
        });
    }

    private CompletableFuture<Void> pause() {
        CompletableFuture<Void> f = new CompletableFuture<>();
        scheduler.schedule(config.replicatePause().toMillis(), () -> f.complete(null));
        return f;
    }

    private List<I2PDestination> peers(Bytes32 key) {
        return table.closest(key, config.k(), scheduler.now());
    }

    private CompletableFuture<Void> email(Bytes32 key) {
        EmailPacket e = storage.email(key);
        if (e == null) {
            return CompletableFuture.completedFuture(null);
        }
        List<I2PDestination> peers = peers(key);
        return askDeleted(peers, key, e.dv()).thenCompose(q -> {
            if (q.found != null) {
                storage.applyDeletion(q.found, scheduler.now());
                deleted++;
                return sendAll(q.unaware, cid -> new EmailDeleteRequest(cid, key, q.found.da()));
            }
            stored += peers.size();
            return sendAll(peers, cid -> new StoreRequest(cid, e));
        });
    }

    private CompletableFuture<Void> indexEntry(Bytes32 mbx, IndexPacket.Entry entry) {
        if (!storage.indexEntries(mbx).contains(entry)) {
            return CompletableFuture.completedFuture(null);
        }
        List<I2PDestination> peers = peers(mbx);
        return askDeleted(peers, entry.key(), entry.dv()).thenCompose(q -> {
            if (q.found != null) {
                storage.applyDeletion(q.found, scheduler.now());
                deleted++;
                IndexDeleteRequest.Item item = new IndexDeleteRequest.Item(entry.key(), q.found.da());
                return sendAll(q.unaware, cid -> new IndexDeleteRequest(cid, mbx, List.of(item)));
            }
            stored += peers.size();
            IndexPacket one = new IndexPacket(mbx, List.of(entry));
            return sendAll(peers, cid -> new StoreRequest(cid, one));
        });
    }

    private CompletableFuture<Void> bundle(Bytes32 bkey) {
        KeyBundle b = storage.bundle(bkey);
        if (b == null) {
            return CompletableFuture.completedFuture(null);
        }
        List<I2PDestination> peers = peers(bkey);
        stored += peers.size();
        List<I2PDestination> lacking = java.util.Collections.synchronizedList(new ArrayList<>());
        List<CompletableFuture<Void>> fs = new ArrayList<>();
        for (I2PDestination p : peers) {
            fs.add(node.askQuietly(p, cid -> new StoreRequest(cid, b)).thenAccept(r -> {
                if (r != null && r.status() == Status.NO_DATA && b.isReplaced()) {
                    lacking.add(p); // it does not know the certificate
                }
            }));
        }
        return CompletableFuture.allOf(fs.toArray(new CompletableFuture<?>[0])).thenCompose(v -> lacking.isEmpty()
                ? CompletableFuture.completedFuture(null)
                : succession(bkey, lacking).thenCompose(x -> sendAll(lacking, cid -> new StoreRequest(cid, b))));
    }

    private CompletableFuture<Void> succession(Bytes32 bkey, List<I2PDestination> peers) {
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (SuccessionPart p : storage.successionParts(bkey)) {
            stored += peers.size();
            chain = chain.thenCompose(v -> sendAll(peers, cid -> new StoreRequest(cid, p)));
        }
        return chain;
    }

    /** Outcome of asking with {@code Y}: a valid deletion record, and who answered "no record". */
    private static final class Query {
        DeletionInfo.Entry found;
        final List<I2PDestination> unaware = new ArrayList<>();
    }

    private CompletableFuture<Query> askDeleted(List<I2PDestination> peers, Bytes32 key, Bytes32 dv) {
        Query q = new Query();
        List<CompletableFuture<Void>> fs = new ArrayList<>();
        for (I2PDestination p : peers) {
            fs.add(node.askQuietly(p, cid -> new DeletionQuery(cid, key)).thenAccept(r -> {
                if (r == null) {
                    return;
                }
                DeletionInfo.Entry e = deletionFor(r, key, dv);
                synchronized (q) {
                    if (e != null) {
                        if (q.found == null) {
                            q.found = e;
                        }
                    } else if (r.status() == Status.NO_DATA) {
                        q.unaware.add(p);
                    }
                }
            }));
        }
        return CompletableFuture.allOf(fs.toArray(new CompletableFuture<?>[0])).thenApply(v -> q);
    }

    /** The entry for {@code key} in a T response, if its {@code DA} matches {@code dv}. */
    private DeletionInfo.Entry deletionFor(Response r, Bytes32 key, Bytes32 dv) {
        if (r.status() != Status.SUCCESS) {
            return null;
        }
        try {
            DataPacket p = r.dataPacket(params);
            if (p instanceof DeletionInfo t) {
                for (DeletionInfo.Entry e : t.entries()) {
                    if (e.key().equals(key) && EmailPacket.dvOf(e.da()).constantTimeEquals(dv)) {
                        return e;
                    }
                }
            }
        } catch (MalformedPacketException e) {
            return null;
        }
        return null;
    }

    private CompletableFuture<Void> sendAll(List<I2PDestination> peers,
            Function<Bytes32, ? extends CommPacket> build) {
        List<CompletableFuture<Response>> fs = new ArrayList<>();
        for (I2PDestination p : peers) {
            fs.add(node.askQuietly(p, build));
        }
        return CompletableFuture.allOf(fs.toArray(new CompletableFuture<?>[0]));
    }
}
