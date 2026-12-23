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
import i2p.tegami.protocol.relay.ReturnData;

/**
 * The mail layer's DHT operations through relays (spec 9.3), so that the
 * storage nodes see a relay, not this node, store, read and delete. Each
 * operation that fails through one set of relays is tried once more through
 * others. When too few relays are known, {@code fallback} decides: with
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

    private boolean direct() {
        if (!Boolean.TRUE.equals(use.get())) {
            return true;
        }
        if (relays.ready()) {
            return false;
        }
        relays.refresh();
        if (Boolean.TRUE.equals(fallback.get())) {
            return true;
        }
        throw new Relays.NoRelaysException("too few relays are known yet (" + relays.known() + ")");
    }

    private <T> CompletableFuture<T> twice(Supplier<CompletableFuture<T>> op) {
        return op.get().handle((v, e) -> e == null ? CompletableFuture.completedFuture(v) : op.get())
                .thenCompose(f -> f);
    }

    private CompletableFuture<Object[]> fetch(byte type, Bytes32 key, int minPow, IndexCursor after) {
        return twice(() -> relays.fetch(type, key, minPow, after));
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
        try {
            if (direct()) {
                return dht.store(packet);
            }
        } catch (Relays.NoRelaysException e) {
            return CompletableFuture.failedFuture(e);
        }
        Bytes32 key = DhtNode.keyOf(packet);
        // the last relay stores it in its own name; the first one taking it is all this node sees
        return send(new StoreRequest(cid(), packet)).thenApply(v -> new DhtNode.StoreResult(key, 1, 1, 1));
    }

    @Override
    public CompletableFuture<Optional<KeyBundle>> retrieveBundle(Bytes32 bkey) {
        try {
            if (direct()) {
                return dht.retrieveBundle(bkey);
            }
        } catch (Relays.NoRelaysException e) {
            return CompletableFuture.failedFuture(e);
        }
        long now = dht.scheduler().now();
        return fetch(DataPacket.TYPE_BUNDLE, bkey, 0, IndexCursor.START).thenApply(r -> packet(r)
                .filter(p -> p instanceof KeyBundle b && valid(b, bkey, now)).map(p -> (KeyBundle) p));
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
        try {
            if (direct()) {
                return dht.retrieveEmailAt(key);
            }
        } catch (Relays.NoRelaysException e) {
            return CompletableFuture.failedFuture(e);
        }
        return fetch(DataPacket.TYPE_EMAIL, key, 0, IndexCursor.START).thenApply(r -> {
            Optional<EmailPacket> e = packet(r).filter(p -> p instanceof EmailPacket x && verified(x, key))
                    .map(p -> (EmailPacket) p);
            return new DhtNode.Located<>(e, List.of());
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
        try {
            if (direct()) {
                return dht.retrieveIndex(mbx, minPow, after);
            }
        } catch (Relays.NoRelaysException e) {
            return CompletableFuture.failedFuture(e);
        }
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
    }

    @Override
    public CompletableFuture<Integer> deleteEmail(Bytes32 key, Bytes32 da, List<I2PDestination> nodes) {
        try {
            if (direct()) {
                return dht.deleteEmail(key, da, nodes);
            }
        } catch (Relays.NoRelaysException e) {
            return CompletableFuture.failedFuture(e);
        }
        return send(new EmailDeleteRequest(cid(), key, da)).thenApply(v -> 1);
    }

    @Override
    public CompletableFuture<Integer> deleteIndexEntries(Bytes32 mbx, List<IndexDeleteRequest.Item> items) {
        try {
            if (direct()) {
                return dht.deleteIndexEntries(mbx, items);
            }
        } catch (Relays.NoRelaysException e) {
            return CompletableFuture.failedFuture(e);
        }
        return send(new IndexDeleteRequest(cid(), mbx, items)).thenApply(v -> items.size());
    }

    @Override
    public CompletableFuture<Optional<DeletionInfo.Entry>> queryDeletion(Bytes32 key, Bytes32 dv) {
        try {
            if (direct()) {
                return dht.queryDeletion(key, dv);
            }
        } catch (Relays.NoRelaysException e) {
            return CompletableFuture.failedFuture(e);
        }
        return fetch(DataPacket.TYPE_DELETION, key, 0, IndexCursor.START).thenApply(r -> {
            Optional<DataPacket> p = packet(r);
            if (p.isEmpty() || !(p.get() instanceof DeletionInfo t)) {
                return Optional.<DeletionInfo.Entry>empty();
            }
            for (DeletionInfo.Entry e : t.entries()) {
                if (e.key().equals(key) && EmailPacket.dvOf(e.da()).constantTimeEquals(dv)) {
                    return Optional.of(e);
                }
            }
            return Optional.<DeletionInfo.Entry>empty();
        });
    }
}
