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

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.comm.IndexDeleteRequest;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.DeletionInfo;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.IndexCursor;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.Succession;

/**
 * The DHT operations the mail layer uses. {@link DhtNode} does them
 * directly, from this node's destination; {@link RelayedNetwork} sends
 * them through relays (spec 9.3), so that the storage nodes do not see who
 * stores, reads or deletes.
 */
public interface MailNetwork {
    CompletableFuture<DhtNode.StoreResult> store(DataPacket packet);

    /**
     * As {@link #store(DataPacket)}, and runs {@code taken} as soon as the
     * packet is on its way: through relays, that is before it is known
     * whether it arrived. It may run although the store then fails.
     */
    default CompletableFuture<DhtNode.StoreResult> store(DataPacket packet, Runnable taken) {
        return store(packet).thenApply(r -> {
            if (r.ok()) {
                taken.run();
            }
            return r;
        });
    }

    CompletableFuture<Optional<KeyBundle>> retrieveBundle(Bytes32 bkey);

    /**
     * The certificate {@code hc} that is stored at {@code bkey}: the reserve key of the address behind {@code bkey}
     * has signed it.
     */
    CompletableFuture<Optional<Succession>> retrieveSuccession(Bytes32 bkey, Bytes32 hc);

    /** An Email packet, with the nodes that had it (empty when they are not known, as through relays). */
    CompletableFuture<DhtNode.Located<EmailPacket>> retrieveEmailAt(Bytes32 key);

    CompletableFuture<DhtNode.IndexPage> retrieveIndex(Bytes32 mbx, int minPow, IndexCursor after);

    /** Deletes an Email packet, on {@code nodes} if they are known, else on the closest nodes. */
    CompletableFuture<Integer> deleteEmail(Bytes32 key, Bytes32 da, List<I2PDestination> nodes);

    CompletableFuture<Integer> deleteIndexEntries(Bytes32 mbx, List<IndexDeleteRequest.Item> items);

    /** The deletion record of {@code key} whose DA matches {@code dv} (spec 9.8). */
    CompletableFuture<Optional<DeletionInfo.Entry>> queryDeletion(Bytes32 key, Bytes32 dv);
}
