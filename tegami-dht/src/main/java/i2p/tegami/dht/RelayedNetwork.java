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

import java.security.SecureRandom;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.InvalidPacketException;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.comm.EmailDeleteRequest;
import i2p.tegami.protocol.comm.IndexDeleteRequest;
import i2p.tegami.protocol.comm.StoreRequest;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.DataPackets;
import i2p.tegami.protocol.data.DeletionInfo;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.IndexCursor;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.Succession;
import i2p.tegami.protocol.data.SuccessionPart;
import i2p.tegami.protocol.relay.ReturnData;

/**
 * The mail layer's DHT operations through relays (spec 9.3), so that the
 * storage nodes see a relay, not this node, store, read and delete. Each
 * operation that fails through one set of relays is tried once more through
 * others. A relay can take a packet and drop it, so a store counts only once
 * the packet has been read back through other relays. When too few relays are
 * known, also after waiting for them a while, {@code fallback} decides: with
 * {@code true} the operation goes directly, as without relays; with
 * {@code false} it fails.
 */
public final class RelayedNetwork implements MailNetwork {
    private final DhtNode dht;
    private final Relays relays;
    private final Supplier<Boolean> fallback;
    private final Supplier<Boolean> use;

    public RelayedNetwork(DhtNode dht, Relays relays, Supplier<Boolean> fallback) {
        this(dht, relays, () -> true, fallback);
    }

    /** With {@code use} false, every operation goes directly (relays turned off in the settings). */
    public RelayedNetwork(DhtNode dht, Relays relays, Supplier<Boolean> use, Supplier<Boolean> fallback) {
        this.dht = dht;
        this.relays = relays;
        this.use = use;
        this.fallback = fallback;
    }

    public Relays relays() {
        return relays;
    }

    /** Whether operations go through relays now. */
    public boolean relayed() {
        return Boolean.TRUE.equals(use.get()) && relays.ready();
    }

    /**
     * How long an operation waits for enough relays before {@code fallback}
     * decides. A node that has just started, or found its router again, first
     * has to find the others; going directly meanwhile would show the storage
     * nodes at every start which mailboxes it reads.
     */
    static final long WAIT_MILLIS = 90_000;
    private static final long LOOK_MILLIS = 1_000;
    private static final long NOT_WAITING = Long.MIN_VALUE;
    /**
     * Since when there are too few relays. With {@code fallback}, the wait is
     * over for all operations at once: where there are no relays, only the
     * first ones take longer.
     */
    private long fewSince = NOT_WAITING;

    /** Whether to go directly, once that is known; fails if relays are required and there are too few. */
    private CompletableFuture<Boolean> direct() {
        CompletableFuture<Boolean> decided = new CompletableFuture<>();
        decide(decided, dht.scheduler().now());
        return decided;
    }

    private void decide(CompletableFuture<Boolean> decided, long asked) {
        if (!Boolean.TRUE.equals(use.get())) {
            decided.complete(true);
            return;
        }
        long now = dht.scheduler().now();
        boolean fall = Boolean.TRUE.equals(fallback.get());
        boolean over;
        synchronized (this) {
            if (relays.ready()) {
                fewSince = NOT_WAITING;
                decided.complete(false);
                return;
            }
            if (fewSince == NOT_WAITING) {
                fewSince = now;
            }
            over = now - (fall ? fewSince : asked) >= WAIT_MILLIS;
        }
        relays.refresh(); // asks each peer only now and then
        if (!over) {
            dht.scheduler().schedule(LOOK_MILLIS, () -> decide(decided, asked));
        } else if (fall) {
            decided.complete(true);
        } else {
            decided.completeExceptionally(new Relays.NoRelaysException(
                    "too few relays are known yet (" + relays.known() + ")"));
        }
    }

    /** Does {@code directly} or {@code relayed}, as {@link #direct} says. */
    private <T> CompletableFuture<T> go(Supplier<CompletableFuture<T>> directly, Supplier<CompletableFuture<T>> relayed) {
        return direct().thenCompose(d -> d ? directly.get() : relayed.get());
    }

    private <T> CompletableFuture<T> twice(Supplier<CompletableFuture<T>> op) {
        return op.get().handle((v, e) -> e == null ? CompletableFuture.completedFuture(v) : op.get())
                .thenCompose(f -> f);
    }

    /** How long a fetch may take before it is also tried through other relays. */
    static final long HEDGE_MILLIS = 25_000;

    /**
     * Fetches through relays; if that fails or takes long, through others as
     * well, and the first answer counts. A path loses a request when I2P loses
     * one of a dozen datagrams, and waiting for the end of its time first
     * took a minute and a half.
     */
    private CompletableFuture<Object[]> fetch(byte type, Bytes32 key, int minPow, IndexCursor after) {
        CompletableFuture<Object[]> result = new CompletableFuture<>();
        Supplier<CompletableFuture<Object[]>> op = () -> relays.fetch(type, key, minPow, after);
        boolean[] second = {false};
        int[] failed = {0};
        Runnable[] again = new Runnable[1];
        java.util.function.BiConsumer<Object[], Throwable> done = (v, e) -> {
            if (e == null) {
                result.complete(v);
                return;
            }
            boolean last;
            synchronized (second) {
                last = ++failed[0] == 2;
            }
            if (last) {
                result.completeExceptionally(e);
            } else {
                again[0].run();
            }
        };
        again[0] = () -> {
            synchronized (second) {
                if (second[0] || result.isDone()) {
                    return;
                }
                second[0] = true;
            }
            op.get().whenComplete(done);
        };
        i2p.tegami.transport.Scheduler.Cancellable timer = dht.scheduler().schedule(HEDGE_MILLIS, again[0]);
        result.whenComplete((v, e) -> timer.cancel());
        op.get().whenComplete(done);
        return result;
    }

    private CompletableFuture<Void> send(i2p.tegami.protocol.comm.CommPacket p) {
        return twice(() -> relays.send(p));
    }

    private static Optional<DataPacket> packet(Object[] r) {
        if ((Integer) r[0] != ReturnData.FOUND) {
            return Optional.empty();
        }
        try {
            return Optional.of(DataPackets.decode((byte[]) r[1], i2p.tegami.protocol.ProtocolParams.DEFAULT));
        } catch (MalformedPacketException e) {
            return Optional.empty();
        }
    }

    private Bytes32 cid() {
        return Bytes32.random(RANDOM);
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    @Override
    public CompletableFuture<DhtNode.StoreResult> store(DataPacket packet) {
        return store(packet, () -> { });
    }

    @Override
    public CompletableFuture<DhtNode.StoreResult> store(DataPacket packet, Runnable taken) {
        return go(() -> dht.store(packet).thenApply(r -> {
                if (r.ok()) {
                    taken.run();
                }
                return r;
            }), () -> {
            Bytes32 key = DhtNode.keyOf(packet);
            // the last relay stores it in its own name; this node only sees the first one take it
            return send(new StoreRequest(cid(), packet)).thenCompose(v -> {
                taken.run();
                return confirm(packet, key, 0);
            });
        });
    }

    /** When to look whether a store has arrived, after the last look: the relays wait up to 10 s together. */
    private static final long[] CONFIRM_AFTER_MILLIS = {8_000, 8_000, 15_000};

    private CompletableFuture<DhtNode.StoreResult> confirm(DataPacket packet, Bytes32 key, int look) {
        if (look == CONFIRM_AFTER_MILLIS.length) {
            return CompletableFuture.completedFuture(new DhtNode.StoreResult(key, 0, 1, 1,
                    java.util.Map.of("not found after a store through relays", 1)));
        }
        CompletableFuture<Void> wait = new CompletableFuture<>();
        dht.scheduler().schedule(CONFIRM_AFTER_MILLIS[look], () -> wait.complete(null));
        return wait.thenCompose(v -> stored(packet)).exceptionally(e -> false)
                .thenCompose(ok -> ok ? CompletableFuture.completedFuture(new DhtNode.StoreResult(key, 1, 1, 1))
                        : confirm(packet, key, look + 1));
    }

    /** Whether {@code packet} can be read from the DHT, or was already read and deleted. */
    private CompletableFuture<Boolean> stored(DataPacket packet) {
        if (packet instanceof KeyBundle b) {
            return retrieveBundle(b.bkey()).thenApply(o -> o.isPresent()
                    && java.util.Objects.equals(o.get().succession(), b.succession()) && o.get().from() >= b.from());
        }
        if (packet instanceof SuccessionPart c) {
            return retrievePart(c.bkey(), c.hash(), c.part()).thenApply(Optional::isPresent);
        }
        if (packet instanceof EmailPacket e) {
            return retrieveEmailAt(e.key()).thenCompose(l -> l.value().isPresent()
                    ? CompletableFuture.completedFuture(true) : deleted(e.key(), e.dv()));
        }
        i2p.tegami.protocol.data.IndexPacket i = (i2p.tegami.protocol.data.IndexPacket) packet;
        i2p.tegami.protocol.data.IndexPacket.Entry x = i.entries().get(0);
        return listed(i.mailbox(), x, IndexCursor.START, 1);
    }

    /** How many pages of an Index are searched for an entry: it is as good as new, and new ones come first. */
    private static final int CONFIRM_PAGES = 4;

    /**
     * Whether an Index has the entry {@code x}, or it was deleted. A full page
     * says nothing about the entries after it: taking it for a yes once left
     * long mails incomplete without anyone noticing.
     */
    private CompletableFuture<Boolean> listed(Bytes32 mbx, i2p.tegami.protocol.data.IndexPacket.Entry x,
            IndexCursor after, int page) {
        // entries with less work are of no interest, and cannot push it away
        return retrieveIndex(mbx, x.pow().difficulty(), after).thenCompose(p -> {
            if (p.entries().stream().anyMatch(y -> y.key().equals(x.key()))) {
                return CompletableFuture.completedFuture(true);
            }
            return p.next().isPresent() && page < CONFIRM_PAGES ? listed(mbx, x, p.next().get(), page + 1)
                    : deleted(x.key(), x.dv());
        });
    }

    private CompletableFuture<Boolean> deleted(Bytes32 key, Bytes32 dv) {
        return queryDeletion(key, dv).thenApply(Optional::isPresent);
    }

    @Override
    public CompletableFuture<Optional<KeyBundle>> retrieveBundle(Bytes32 bkey) {
        return go(() -> dht.retrieveBundle(bkey), () -> {
            long now = dht.scheduler().now();
            return fetch(DataPacket.TYPE_BUNDLE, bkey, 0, IndexCursor.START).thenApply(r -> packet(r)
                    .filter(p -> p instanceof KeyBundle b && valid(b, bkey, now)).map(p -> (KeyBundle) p));
        });
    }

    @Override
    public CompletableFuture<Optional<Succession>> retrieveSuccession(Bytes32 bkey, Bytes32 hc) {
        return go(() -> dht.retrieveSuccession(bkey, hc),
                () -> DhtNode.joined(bkey, hc, part -> retrievePart(bkey, hc, part)));
    }

    private CompletableFuture<Optional<SuccessionPart>> retrievePart(Bytes32 bkey, Bytes32 hc, int part) {
        return fetch(DataPacket.TYPE_SUCCESSION, bkey, part, new IndexCursor(0, hc))
                .thenApply(r -> packet(r).map(p -> DhtNode.fits(p, bkey, hc, part)));
    }

    private static boolean valid(KeyBundle b, Bytes32 bkey, long now) {
        try {
            b.verifyForStorage(bkey, now);
            return b.bkey().equals(bkey);
        } catch (InvalidPacketException e) {
            return false;
        }
    }

    @Override
    public CompletableFuture<DhtNode.Located<EmailPacket>> retrieveEmailAt(Bytes32 key) {
        return go(() -> dht.retrieveEmailAt(key), () -> {
            return fetch(DataPacket.TYPE_EMAIL, key, 0, IndexCursor.START).thenApply(r -> {
                Optional<EmailPacket> e = packet(r).filter(p -> p instanceof EmailPacket x && verified(x, key))
                        .map(p -> (EmailPacket) p);
                return new DhtNode.Located<>(e, List.of());
            });
        });
    }

    private static boolean verified(EmailPacket e, Bytes32 key) {
        try {
            e.verifyKey();
            return e.key().equals(key);
        } catch (InvalidPacketException ex) {
            return false;
        }
    }

    @Override
    public CompletableFuture<DhtNode.IndexPage> retrieveIndex(Bytes32 mbx, int minPow, IndexCursor after) {
        return go(() -> dht.retrieveIndex(mbx, minPow, after), () -> {
            return fetch(DataPacket.TYPE_INDEX, mbx, minPow, after).thenApply(r -> {
                if ((Integer) r[0] != ReturnData.FOUND) {
                    return new DhtNode.IndexPage(List.of(), Optional.empty());
                }
                try {
                    return RelayService.IndexPages.decode(mbx, (byte[]) r[1], dht.params());
                } catch (MalformedPacketException e) {
                    throw new Relays.NoRelaysException("a malformed Index page: " + e.getMessage());
                }
            });
        });
    }

    @Override
    public CompletableFuture<Integer> deleteEmail(Bytes32 key, Bytes32 da, List<I2PDestination> nodes) {
        return go(() -> dht.deleteEmail(key, da, nodes),
                () -> send(new EmailDeleteRequest(cid(), key, da)).thenApply(v -> 1));
    }

    @Override
    public CompletableFuture<Integer> deleteIndexEntries(Bytes32 mbx, List<IndexDeleteRequest.Item> items) {
        return go(() -> dht.deleteIndexEntries(mbx, items),
                () -> send(new IndexDeleteRequest(cid(), mbx, items)).thenApply(v -> items.size()));
    }

    @Override
    public CompletableFuture<Optional<DeletionInfo.Entry>> queryDeletion(Bytes32 key, Bytes32 dv) {
        return go(() -> dht.queryDeletion(key, dv), () -> {
            return fetch(DataPacket.TYPE_DELETION, key, 0, IndexCursor.START).thenApply(r -> {
                Optional<DataPacket> p = packet(r);
                if (!p.isPresent() || !(p.get() instanceof DeletionInfo t)) {
                    return Optional.<DeletionInfo.Entry>empty();
                }
                for (DeletionInfo.Entry e : t.entries()) {
                    if (e.key().equals(key) && EmailPacket.dvOf(e.da()).constantTimeEquals(dv)) {
                        return Optional.of(e);
                    }
                }
                return Optional.<DeletionInfo.Entry>empty();
            });
        });
    }
}
