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

package i2p.tegami.core;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import i2p.tegami.dht.DhtConfig;
import i2p.tegami.dht.DhtNode;
import i2p.tegami.dht.MemoryPacketStore;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.transport.Messenger;
import i2p.tegami.transport.RateLimits;
import i2p.tegami.transport.VirtualScheduler;
import i2p.tegami.transport.sim.NetworkConditions;
import i2p.tegami.transport.sim.SimNetwork;

/** A DHT on a simulated network, with mail clients on some of its nodes. */
final class MailNet {
    static final SecureRandom R = new SecureRandom();
    static final ProtocolParams P = ProtocolParams.DEFAULT;
    static final byte[] PASSWORD = "pw".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    final VirtualScheduler scheduler = new VirtualScheduler(1_797_400_000_000L);
    final SimNetwork net;
    final List<DhtNode> nodes = new ArrayList<>();
    /** What each node stores. */
    final List<MemoryPacketStore> stores = new ArrayList<>();
    final MailConfig config;
    /** Virtual time the last {@link #await} took. */
    long lastWait;

    MailNet(NetworkConditions conditions, long seed, int size, MailConfig config) {
        this(conditions, seed, size, config, DhtConfig.DEFAULT.withPowFloor(config.powFloor()));
    }

    MailNet(NetworkConditions conditions, long seed, int size, MailConfig config, DhtConfig dhtConfig) {
        this.net = new SimNetwork(scheduler, conditions, seed);
        this.config = config;
        Random random = new Random(seed);
        List<I2PDestination> builtins = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            i2p.tegami.transport.sim.SimNetwork.SimTransport t = net.addNode();
            transports.add(t);
            Messenger m = new Messenger(t, scheduler, P, R, RateLimits.DEFAULT,
                    Messenger.DEFAULT_TIMEOUT, Messenger.DEFAULT_MAX_PENDING);
            MemoryPacketStore store = new MemoryPacketStore();
            stores.add(store);
            DhtNode d = new DhtNode(m, scheduler, store, dhtConfig, P,
                    new Random(random.nextLong()), () -> null);
            nodes.add(d);
            if (i < 3) {
                builtins.add(d.localDestination());
            }
        }
        for (DhtNode d : nodes) {
            await(d.bootstrap(builtins));
            d.start();
        }
    }

    final List<i2p.tegami.transport.sim.SimNetwork.SimTransport> transports = new ArrayList<>();

    /** Makes every node a relay (M7). */
    void enableRelays() throws Exception {
        for (int i = 0; i < nodes.size(); i++) {
            nodes.get(i).enableRelaying(i2p.tegami.dht.RelayKeys.load(null, nodes.get(i).localDestination(),
                    transports.get(i).signingSeed(), new java.security.SecureRandom()));
        }
    }

    /** A client whose DHT operations go through relays only. */
    MailClient relayedClient(Path dir, int node) throws Exception {
        i2p.tegami.dht.Relays relays = new i2p.tegami.dht.Relays(nodes.get(node), i2p.tegami.dht.Relays.Settings.DEFAULT,
                new java.security.SecureRandom());
        await(relays.refresh());
        LocalStore s = LocalStore.create(dir, PASSWORD, LocalStoreTest.cheap(), R);
        return new MailClient(new i2p.tegami.dht.RelayedNetwork(nodes.get(node), relays, () -> false), scheduler, s,
                config, P, R);
    }

    MailClient client(Path dir, int node) throws Exception {
        return client(dir, nodes.get(node));
    }

    MailClient client(Path dir, i2p.tegami.dht.MailNetwork network) throws Exception {
        LocalStore s = LocalStore.create(dir, PASSWORD, LocalStoreTest.cheap(), R);
        return new MailClient(network, scheduler, s, config, P, R);
    }

    MailClient reopen(Path dir, int node) throws Exception {
        return new MailClient(nodes.get(node), scheduler, LocalStore.open(dir, PASSWORD, R), config, P, R);
    }

    /** Runs virtual time until {@code f} completes (at most six hours); rethrows its failure. */
    <T> T await(CompletableFuture<T> f) {
        long start = scheduler.now();
        if (!scheduler.runUntil(f::isDone, 6 * 3_600_000L)) {
            throw new AssertionError("not done within six hours of virtual time");
        }
        lastWait = scheduler.now() - start;
        try {
            return f.join();
        } catch (CompletionException e) {
            Throwable c = e.getCause();
            if (c instanceof RuntimeException r) {
                throw r;
            }
            throw new AssertionError(c);
        }
    }

    /** The failure of {@code f}, or {@code null} if it succeeded. */
    Throwable failure(CompletableFuture<?> f) {
        scheduler.runUntil(f::isDone, 3_600_000L);
        try {
            f.join();
            return null;
        } catch (CompletionException e) {
            return e.getCause();
        }
    }

    void run(long millis) {
        scheduler.advance(millis);
    }

    /** Email packets and Index entries held across all nodes. */
    int[] dhtMail() {
        int e = 0;
        int i = 0;
        for (DhtNode d : nodes) {
            int[] c = d.storage().counts();
            e += c[0];
            i += c[1];
        }
        return new int[] {e, i};
    }
}
