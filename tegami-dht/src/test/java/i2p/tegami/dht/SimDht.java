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
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.data.NodeRecord;
import i2p.tegami.transport.Messenger;
import i2p.tegami.transport.RateLimits;
import i2p.tegami.transport.VirtualScheduler;
import i2p.tegami.transport.sim.NetworkConditions;
import i2p.tegami.transport.sim.SimNetwork;

/** Many DHT nodes on one simulated network, in virtual time. */
final class SimDht {
    final VirtualScheduler scheduler = new VirtualScheduler(TestPackets.T0);
    final SimNetwork net;
    final Random random;
    final DhtConfig config;
    final List<Node> nodes = new ArrayList<>();
    private final java.util.Set<Node> gone = new java.util.HashSet<>();

    /** A node with its transport, so that it can be taken offline. */
    record Node(SimNetwork.SimTransport transport, Messenger messenger, DhtNode dht) {
        I2PDestination destination() {
            return dht.localDestination();
        }
    }

    SimDht(NetworkConditions conditions, long seed, DhtConfig config) {
        this.net = new SimNetwork(scheduler, conditions, seed);
        this.random = new Random(seed);
        this.config = config;
    }

    Node add() {
        return add(() -> null);
    }

    Node add(java.util.function.Supplier<NodeRecord> record) {
        return add(record, net.addNode());
    }

    /** One of an attacker, who chooses where it is. */
    Node add(java.util.function.Predicate<I2PDestination> wanted) {
        return add(() -> null, net.addNode(wanted));
    }

    private Node add(java.util.function.Supplier<NodeRecord> record, SimNetwork.SimTransport t) {
        Messenger m = new Messenger(t, scheduler, TestPackets.P, TestPackets.R, RateLimits.DEFAULT,
                Messenger.DEFAULT_TIMEOUT, Messenger.DEFAULT_MAX_PENDING);
        DhtNode d = new DhtNode(m, scheduler, new MemoryPacketStore(), config, TestPackets.P,
                new Random(random.nextLong()), record);
        Node n = new Node(t, m, d);
        nodes.add(n);
        return n;
    }

    /** Adds a node, bootstraps it from {@code builtins} and starts its maintenance. */
    Node join(List<I2PDestination> builtins) {
        Node n = add();
        await(n.dht().bootstrap(builtins));
        n.dht().start();
        return n;
    }

    void leave(Node n) {
        n.transport().setOnline(false);
        n.dht().close();
        gone.add(n);
    }

    List<Node> online() {
        List<Node> out = new ArrayList<>();
        for (Node n : nodes) {
            if (!gone.contains(n)) {
                out.add(n);
            }
        }
        return out;
    }

    /** Runs virtual time until {@code f} completes (at most 10 virtual minutes). */
    <T> T await(CompletableFuture<T> f) {
        if (!scheduler.runUntil(f::isDone, 600_000)) {
            throw new AssertionError("not done in 10 virtual minutes");
        }
        return f.join();
    }

    void run(long millis) {
        scheduler.advance(millis);
    }

    /** The online nodes whose IDs are closest to {@code key}, by brute force. */
    List<I2PDestination> trueClosest(Bytes32 key, int k) {
        List<I2PDestination> all = new ArrayList<>();
        for (Node n : online()) {
            all.add(n.destination());
        }
        all.sort(Distance.byDistanceTo(key));
        return all.subList(0, Math.min(k, all.size()));
    }
}
