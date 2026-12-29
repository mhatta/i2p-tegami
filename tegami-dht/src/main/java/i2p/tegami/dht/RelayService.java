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

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.DecryptionException;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.comm.CommPacket;
import i2p.tegami.protocol.comm.DeletionQuery;
import i2p.tegami.protocol.comm.EmailDeleteRequest;
import i2p.tegami.protocol.comm.FetchRequest;
import i2p.tegami.protocol.comm.IndexDeleteRequest;
import i2p.tegami.protocol.comm.RelayRequest;
import i2p.tegami.protocol.comm.RelayReturn;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.protocol.comm.StoreRequest;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.relay.RelayLayer;
import i2p.tegami.protocol.relay.ReturnData;
import i2p.tegami.protocol.relay.ReturnPath;
import i2p.tegami.transport.Futures;
import i2p.tegami.transport.Reply;

/**
 * A node's part in relaying (spec 8.3): opening one layer of an {@code R}
 * and forwarding or executing it after its delay, fetching for a {@code G},
 * and passing a {@code K} on along its return path. It also takes the
 * {@code K}s that answer this node's own relayed fetches. A relay keeps
 * what it has seen (the sealed part of each {@code R}, the first block of
 * each {@code K}) for {@link #SEEN_MILLIS} and refuses it a second time: a
 * return path used twice would reuse its layer keys (M6 audit).
 */
final class RelayService {
    /** How long a relay remembers what it relayed. */
    static final long SEEN_MILLIS = 24 * 3_600_000L;
    static final int SEEN_MAX = 200_000;
    /** The longest delay a relay waits; a layer asking for more waits this long. */
    static final long MAX_DELAY_SECONDS = 600;
    /**
     * How many packets a relay carries at once (waiting for their delay or
     * for the next node's answer), in all, from one sender and to one node:
     * they are kept in memory, up to {@link #MAX_DELAY_SECONDS}, and to one
     * node they share a queue with this node's own requests. More are
     * refused with status 9, and the sender takes another relay.
     */
    static final int MAX_CARRIED = 1000;
    static final int MAX_CARRIED_PER_PEER = 100;

    private final DhtNode dht;
    private final ProtocolParams params;
    private final SecureRandom random;
    private volatile RelayKeys keys;
    private final Map<String, Long> seen = new LinkedHashMap<>();

    /** A fetch of this node through relays, waiting for its K. */
    record Pending(List<byte[]> keys, CompletableFuture<byte[]> result) {
    }

    private int carried;
    private final Map<I2PDestination, Integer> carriedFrom = new java.util.HashMap<>();
    private final Map<I2PDestination, Integer> carriedTo = new java.util.HashMap<>();
    private final Map<Long, Pending> pending = new LinkedHashMap<>();
    private long nextPending;

    RelayService(DhtNode dht, ProtocolParams params, SecureRandom random) {
        this.dht = dht;
        this.params = params;
        this.random = random;
    }

    void setKeys(RelayKeys keys) {
        this.keys = keys;
    }

    RelayKeys keys() {
        return keys;
    }

    /** Waits for the K that answers a fetch with return layer keys {@code k}. */
    synchronized long expect(List<byte[]> k, CompletableFuture<byte[]> result) {
        long id = nextPending++;
        pending.put(id, new Pending(k, result));
        result.whenComplete((v, e) -> forget(id));
        return id;
    }

    private synchronized void forget(long id) {
        pending.remove(id);
    }

    // ---- R

    Reply onRelay(I2PDestination from, RelayRequest r, long now) {
        RelayKeys k = keys;
        if (k == null) {
            return Reply.of(Status.INVALID_PACKET); // this node does not relay
        }
        RelayLayer layer = null;
        for (byte[] seed : k.openingSeeds(now)) {
            try {
                layer = RelayLayer.open(seed, r.sealed(), params);
                break;
            } catch (DecryptionException e) {
                // sealed for another of our keys, or not for us
            } catch (MalformedPacketException e) {
                return Reply.of(Status.INVALID_PACKET);
            }
        }
        if (layer == null) {
            return Reply.of(Status.INVALID_PACKET);
        }
        RelayLayer l = layer;
        return carry(from, l.next(), "R" + digest(r.sealed()), l.delaySeconds(), now, () -> {
            if (l.action() == RelayLayer.FORWARD) {
                RelayRequest inner = (RelayRequest) l.inner();
                return dht.handOn(l.next(), cid -> inner.repadded(cid, params, random));
            }
            return execute(l.inner());
        });
    }

    /**
     * Does {@code work} after the delay, unless the packet was seen before or
     * this relay carries enough already.
     *
     * @param to the next node, or {@code null} if this is the last relay
     */
    private Reply carry(I2PDestination from, I2PDestination to, String id, long delaySeconds, long now,
            java.util.function.Supplier<CompletableFuture<?>> work) {
        synchronized (this) {
            if (carried >= MAX_CARRIED || carriedFrom.getOrDefault(from, 0) >= MAX_CARRIED_PER_PEER
                    || to != null && carriedTo.getOrDefault(to, 0) >= MAX_CARRIED_PER_PEER) {
                return Reply.of(Status.RATE_LIMITED);
            }
            if (!firstTime(id, now)) {
                return Reply.of(Status.DUPLICATE);
            }
            carried++;
            carriedFrom.merge(from, 1, Integer::sum);
            if (to != null) {
                carriedTo.merge(to, 1, Integer::sum);
            }
        }
        dht.scheduler().schedule(Math.min(delaySeconds, MAX_DELAY_SECONDS) * 1000, () -> {
            CompletableFuture<?> done;
            try {
                done = work.get();
            } catch (RuntimeException e) {
                done = Futures.failed(e);
            }
            done.whenComplete((v, e) -> release(from, to));
        });
        return Reply.of(Status.SUCCESS);
    }

    private synchronized void release(I2PDestination from, I2PDestination to) {
        carried--;
        carriedFrom.computeIfPresent(from, (d, n) -> n > 1 ? n - 1 : null);
        if (to != null) {
            carriedTo.computeIfPresent(to, (d, n) -> n > 1 ? n - 1 : null);
        }
    }

    /** Packets carried now. */
    synchronized int carried() {
        return carried;
    }

    /** What the last relay does: the request, in its own name (spec 8.3). */
    private CompletableFuture<?> execute(CommPacket inner) {
        if (inner instanceof StoreRequest s) {
            return dht.store(s.data());
        }
        if (inner instanceof EmailDeleteRequest d) {
            return dht.deleteEmail(d.key(), d.da());
        }
        if (inner instanceof IndexDeleteRequest x) {
            return dht.deleteIndexEntries(x.mailbox(), x.items());
        }
        if (inner instanceof FetchRequest g) {
            return fetch(g).thenCompose(data -> dht.handOn(g.first(),
                    cid -> new RelayReturn(cid, g.returnPath(), data)));
        }
        // a Y with nowhere to answer: a fetch with DTYP T is the way to ask through relays
        return CompletableFuture.completedFuture(null);
    }

    /** The DATA of the K that answers {@code g}. */
    private CompletableFuture<byte[]> fetch(FetchRequest g) {
        CompletableFuture<Optional<byte[]>> got;
        switch (g.dataType()) {
            case DataPacket.TYPE_EMAIL -> got = dht.retrieveEmail(g.key()).thenApply(o -> o.map(DataPacket::encode));
            case DataPacket.TYPE_BUNDLE -> got = dht.retrieveBundle(g.key()).thenApply(o -> o.map(DataPacket::encode));
            case DataPacket.TYPE_SUCCESSION -> got = dht.retrieveSuccessionPart(g.key(), g.after().key(), g.minPow())
                    .thenApply(o -> o.map(DataPacket::encode));
            case DataPacket.TYPE_DELETION -> got = dht.retrieveDeletion(g.key()).thenApply(o -> o.map(DataPacket::encode));
            case DataPacket.TYPE_INDEX -> got = dht.retrieveIndex(g.key(), g.minPow(), g.after())
                    .thenApply(page -> page.entries().isEmpty() ? Optional.empty()
                            : Optional.of(IndexPages.encode(g.key(), page)));
            default -> got = CompletableFuture.completedFuture(Optional.empty());
        }
        return got.handle((o, e) -> e != null || o == null || !o.isPresent()
                ? ReturnData.encode(ReturnData.NO_DATA, new byte[0], random)
                : ReturnData.encode(ReturnData.FOUND, o.get(), random));
    }

    // ---- K

    Reply onReturn(I2PDestination from, RelayReturn k, long now) {
        if (answersOwnFetch(k.data())) {
            return Reply.of(Status.SUCCESS);
        }
        RelayKeys rk = keys;
        if (rk == null) {
            return Reply.of(Status.INVALID_PACKET);
        }
        byte[] ret = k.returnPath();
        ReturnPath.Processed p = null;
        for (byte[] seed : rk.openingSeeds(now)) {
            try {
                p = ReturnPath.process(seed, ret, k.data(), params, random);
                break;
            } catch (DecryptionException e) {
                // not this key
            } catch (MalformedPacketException e) {
                return Reply.of(Status.INVALID_PACKET);
            }
        }
        if (p == null) {
            return Reply.of(Status.INVALID_PACKET);
        }
        ReturnPath.Processed q = p;
        // a return path is used once (spec 8.3)
        String id = "K" + digest(java.util.Arrays.copyOf(ret, ReturnPath.BLOCK_SIZE));
        return carry(from, q.hop().next(), id, q.hop().delaySeconds(), now,
                () -> dht.handOn(q.hop().next(), cid -> new RelayReturn(cid, q.returnPath(), q.data())));
    }

    /** Whether DATA opens with the layer keys of one of this node's fetches; completes it if so. */
    private boolean answersOwnFetch(byte[] data) {
        Pending[] waiting;
        synchronized (this) {
            waiting = pending.values().toArray(new Pending[0]);
        }
        for (Pending w : waiting) {
            try {
                byte[] plain = ReturnPath.unwrap(w.keys(), data);
                w.result().complete(plain);
                return true;
            } catch (DecryptionException e) {
                // another fetch's
            }
        }
        return false;
    }

    // ---- what was seen

    private synchronized boolean firstTime(String key, long now) {
        Iterator<Map.Entry<String, Long>> it = seen.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> e = it.next();
            if (e.getValue() + SEEN_MILLIS > now && seen.size() <= SEEN_MAX) {
                break;
            }
            it.remove();
        }
        return seen.putIfAbsent(key, now) == null;
    }

    private static String digest(byte[] b) {
        try {
            return Bytes.toHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** An Index page as the payload of a K: {@code MORE u8 ‖ [BTIME u64 ‖ BKEY[32]] ‖ I packet}. */
    static final class IndexPages {
        private IndexPages() {
        }

        static byte[] encode(Bytes32 mbx, DhtNode.IndexPage page) {
            List<IndexPacket.Entry> e = page.entries();
            java.util.Optional<i2p.tegami.protocol.data.IndexCursor> next = page.next();
            if (e.size() > Protocol.INDEX_RESPONSE_MAX) {
                e = e.subList(0, Protocol.INDEX_RESPONSE_MAX);
                next = java.util.Optional.of(i2p.tegami.protocol.data.IndexCursor.after(e.get(e.size() - 1)));
            }
            i2p.tegami.protocol.ByteWriter w = new i2p.tegami.protocol.ByteWriter();
            if (next.isPresent()) {
                w.u8(1).u64(next.get().time()).bytes32(next.get().key());
            } else {
                w.u8(0);
            }
            w.bytes(new IndexPacket(mbx, e).encode());
            return w.toByteArray();
        }

        static DhtNode.IndexPage decode(Bytes32 mbx, byte[] payload, ProtocolParams params)
                throws MalformedPacketException {
            i2p.tegami.protocol.ByteReader r = new i2p.tegami.protocol.ByteReader(payload);
            java.util.Optional<i2p.tegami.protocol.data.IndexCursor> next = java.util.Optional.empty();
            if (r.u8("MORE") == 1) {
                next = java.util.Optional.of(new i2p.tegami.protocol.data.IndexCursor(r.u64("BTIME"), r.bytes32("BKEY")));
            }
            DataPacket p = i2p.tegami.protocol.data.DataPackets.decode(r.rest(), params);
            if (!(p instanceof IndexPacket ip) || !ip.mailbox().equals(mbx)) {
                throw new MalformedPacketException("not the Index asked for");
            }
            List<IndexPacket.Entry> ok = new java.util.ArrayList<>();
            for (IndexPacket.Entry x : ip.entries()) {
                if (x.pow().verify(mbx, x.key())) {
                    ok.add(x);
                }
            }
            return new DhtNode.IndexPage(ok, next);
        }
    }
}
