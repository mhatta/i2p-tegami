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

package i2p.tegami.client;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;

import i2p.tegami.dht.DhtNode;
import i2p.tegami.dht.MailNetwork;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.comm.IndexDeleteRequest;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.DeletionInfo;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.IndexCursor;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.Succession;
import i2p.tegami.transport.Futures;

/**
 * The network of a mail client that is there before the node runs, so that
 * saved mail can be read without the router. Until then every operation
 * fails; nobody asks for one, except what runs by itself.
 */
final class LateNetwork implements MailNetwork {
    private final Supplier<MailNetwork> network;

    /** @param network the network, or {@code null} while there is none */
    LateNetwork(Supplier<MailNetwork> network) {
        this.network = network;
    }

    private <T> CompletableFuture<T> with(Function<MailNetwork, CompletableFuture<T>> f) {
        MailNetwork n = network.get();
        return n == null ? Futures.failed(new ClientException(ClientException.Reason.NOT_CONNECTED,
                "not connected to I2P yet")) : f.apply(n);
    }

    @Override
    public CompletableFuture<DhtNode.StoreResult> store(DataPacket packet) {
        return with(n -> n.store(packet));
    }

    @Override
    public CompletableFuture<DhtNode.StoreResult> store(DataPacket packet, Runnable taken) {
        return with(n -> n.store(packet, taken));
    }

    @Override
    public CompletableFuture<Optional<KeyBundle>> retrieveBundle(Bytes32 bkey) {
        return with(n -> n.retrieveBundle(bkey));
    }

    @Override
    public CompletableFuture<Optional<Succession>> retrieveSuccession(Bytes32 bkey, Bytes32 hc) {
        return with(n -> n.retrieveSuccession(bkey, hc));
    }

    @Override
    public CompletableFuture<DhtNode.Located<EmailPacket>> retrieveEmailAt(Bytes32 key) {
        return with(n -> n.retrieveEmailAt(key));
    }

    @Override
    public CompletableFuture<DhtNode.IndexPage> retrieveIndex(Bytes32 mbx, int minPow, IndexCursor after) {
        return with(n -> n.retrieveIndex(mbx, minPow, after));
    }

    @Override
    public CompletableFuture<Integer> deleteEmail(Bytes32 key, Bytes32 da, List<I2PDestination> nodes) {
        return with(n -> n.deleteEmail(key, da, nodes));
    }

    @Override
    public CompletableFuture<Integer> deleteIndexEntries(Bytes32 mbx, List<IndexDeleteRequest.Item> items) {
        return with(n -> n.deleteIndexEntries(mbx, items));
    }

    @Override
    public CompletableFuture<Optional<DeletionInfo.Entry>> queryDeletion(Bytes32 key, Bytes32 dv) {
        return with(n -> n.queryDeletion(key, dv));
    }
}
