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

package i2p.tegami.transport.sim;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;

import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.transport.DatagramHandler;
import i2p.tegami.transport.Transport;
import i2p.tegami.transport.TransportException;
import i2p.tegami.transport.VirtualScheduler;

/**
 * An in-process network of simulated nodes (implementation plan, M2): datagrams
 * are delivered through a {@link VirtualScheduler} with random delay and loss.
 * Nodes can be taken offline and links cut, to simulate churn and partitions.
 * With the same seed, a run is reproducible.
 */
public final class SimNetwork {
    private final VirtualScheduler scheduler;
    private final Random random;
    private final Map<I2PDestination, SimTransport> nodes = new LinkedHashMap<>();
    private final Set<List<I2PDestination>> cut = new HashSet<>();
    private NetworkConditions conditions;
    private long delivered;
    private long lost;

    public SimNetwork(VirtualScheduler scheduler, NetworkConditions conditions, long seed) {
        this.scheduler = scheduler;
        this.conditions = conditions;
        this.random = new Random(seed);
    }

    public VirtualScheduler scheduler() {
        return scheduler;
    }

    /** Creates a node with a fresh EdDSA destination. */
    public SimTransport addNode() {
        return addNode(d -> true);
    }

    /** As above, with one that {@code wanted} takes: an attacker makes destinations until one is where he wants it. */
    public SimTransport addNode(java.util.function.Predicate<I2PDestination> wanted) {
        byte[] seed;
        I2PDestination d;
        do {
            seed = new byte[32];
            random.nextBytes(seed);
            byte[] pub = new Ed25519PrivateKeyParameters(seed).generatePublicKey().getEncoded();
            d = I2PDestination.build(pub, 0, (byte) random.nextInt());
        } while (!wanted.test(d));
        SimTransport t = new SimTransport(d);
        t.seed = seed;
        nodes.put(d, t);
        return t;
    }

    public List<SimTransport> nodes() {
        return Collections.unmodifiableList(new ArrayList<>(nodes.values()));
    }

    public void setConditions(NetworkConditions conditions) {
        this.conditions = conditions;
    }

    /** Stops all traffic between {@code a} and {@code b}, both ways. */
    public void cut(I2PDestination a, I2PDestination b) {
        cut.add(List.of(a, b));
        cut.add(List.of(b, a));
    }

    /** Restores the link between {@code a} and {@code b}. */
    public void heal(I2PDestination a, I2PDestination b) {
        cut.remove(List.of(a, b));
        cut.remove(List.of(b, a));
    }

    /** Datagrams delivered so far. */
    public long delivered() {
        return delivered;
    }

    /** Datagrams lost so far (random loss, offline nodes, cut links). */
    public long lost() {
        return lost;
    }

    private void route(SimTransport from, I2PDestination to, byte[] payload) {
        SimTransport target = nodes.get(to);
        if (target == null || cut.contains(List.of(from.local, to)) || random.nextDouble() < conditions.lossRate()) {
            lost++;
            return;
        }
        long span = conditions.maxLatencyMillis() - conditions.minLatencyMillis();
        long delay = conditions.minLatencyMillis() + (span == 0 ? 0 : (long) (random.nextDouble() * (span + 1)));
        byte[] copy = payload.clone();
        scheduler.schedule(delay, () -> {
            if (!target.online) {
                lost++;
                return;
            }
            DatagramHandler h = target.handler;
            if (h == null) {
                lost++;
                return;
            }
            delivered++;
            h.onDatagram(from.local, copy);
        });
    }

    /** One simulated node. */
    public final class SimTransport implements Transport {
        private final I2PDestination local;
        private volatile DatagramHandler handler;
        private boolean online = true;
        private boolean closed;
        private boolean router = true;
        private final List<Runnable> reconnected = new ArrayList<>();
        private byte[] seed;

        private SimTransport(I2PDestination local) {
            this.local = local;
        }

        @Override
        public byte[] signingSeed() {
            return seed.clone();
        }

        @Override
        public I2PDestination localDestination() {
            return local;
        }

        @Override
        public void send(I2PDestination to, byte[] payload) throws TransportException {
            if (closed) {
                throw new TransportException("transport closed");
            }
            if (!router) {
                throw new TransportException("no router");
            }
            if (payload.length > Protocol.MAX_DGRAM) {
                throw new TransportException("datagram of " + payload.length + " bytes exceeds MAX_DGRAM");
            }
            if (!online) {
                lost++;
                return;
            }
            route(this, to, payload);
        }

        @Override
        public void setHandler(DatagramHandler handler) {
            this.handler = handler;
        }

        /** Takes the node off the network (datagrams to and from it are lost) or back on. */
        public void setOnline(boolean online) {
            this.online = online;
        }

        /** Stops the node's router, which the node notices, unlike {@link #setOnline}; or starts it again. */
        public void setRouter(boolean up) {
            boolean again = up && !router;
            router = up;
            online = up;
            if (again) {
                reconnected.forEach(Runnable::run);
            }
        }

        @Override
        public Connection connection() {
            return router ? Connection.UP : Connection.DOWN;
        }

        @Override
        public String connectionProblem() {
            return router ? null : "no router";
        }

        @Override
        public void onReconnect(Runnable task) {
            reconnected.add(task);
        }

        public boolean isOnline() {
            return online;
        }

        @Override
        public void close() {
            closed = true;
            online = false;
            nodes.remove(local);
        }
    }
}
