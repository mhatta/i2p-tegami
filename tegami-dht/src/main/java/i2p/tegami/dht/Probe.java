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

import java.util.concurrent.CompletableFuture;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.comm.StoreRequest;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.IndexCursor;
import i2p.tegami.protocol.relay.ReturnData;

/**
 * The single steps of what a node does, to measure them one by one
 * ({@code tegami-measure network}). Nothing else uses this: a program that
 * sends mail must not choose other paths than the rest does, or it could be told
 * apart from them.
 */
public final class Probe {
    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();
    private final DhtNode dht;
    private final Relays relays;

    public Probe(DhtNode dht, Relays relays) {
        this.dht = dht;
        this.relays = relays;
    }

    /**
     * Has the node do without the nodes with these {@code .b32.i2p} names: it
     * neither asks them nor stores with them, as if they were not there. For
     * nodes on the same router, which are reached without any tunnel. To be
     * called before the node runs.
     */
    public void leaveOut(java.util.Collection<String> names) {
        dht.routingTable().leaveOut(names);
    }

    /** The names of the nodes left out that were come across. */
    public java.util.Set<String> metLeftOut() {
        return dht.routingTable().metLeftOut();
    }

    /** How a node answered: {@code times} has how long each answer took. */
    public record Answered(String name, int asked, java.util.List<Long> times) {
    }

    private final java.util.Map<String, Answered> answered = new java.util.TreeMap<>();

    /** From now on counts what each node answers, whatever it is asked for. */
    public void countAnswers() {
        dht.setAnswers((to, ok, millis) -> {
            synchronized (answered) {
                Answered a = answered.getOrDefault(to.b32(), new Answered(to.b32(), 0, java.util.List.of()));
                java.util.List<Long> times = new java.util.ArrayList<>(a.times());
                if (ok) {
                    times.add(millis);
                }
                answered.put(to.b32(), new Answered(a.name(), a.asked() + 1, times));
            }
        });
    }

    public java.util.List<Answered> answers() {
        synchronized (answered) {
            return java.util.List.copyOf(answered.values());
        }
    }

    /** Asks a peer for its node record; whether it answered. */
    public CompletableFuture<Boolean> ask(I2PDestination peer) {
        return dht.askQuietly(peer, i2p.tegami.protocol.comm.NodeRecordRequest::new).thenApply(r -> r != null);
    }

    private Relays through(int hops) {
        Relays.Settings s = relays.settings();
        return relays.with(new Relays.Settings(hops, hops, hops, s.sendDelay(), s.fetchDelay(), s.timeoutMillis()));
    }

    /** Whether enough relays are known for so many each way. */
    public boolean ready(int hops) {
        return through(hops).ready();
    }

    /**
     * Stores {@code p} through {@code hops} relays, once; done when the first
     * one took it. Whether it arrives, {@link #isHere} and {@link #isElsewhere} tell.
     */
    public CompletableFuture<Void> store(DataPacket p, int hops) {
        return through(hops).send(new StoreRequest(Bytes32.random(RANDOM), p));
    }

    /** Fetches an Email packet through {@code hops} relays there and as many back, once; whether it came. */
    public CompletableFuture<Boolean> fetch(Bytes32 key, int hops) {
        return through(hops).fetch(DataPacket.TYPE_EMAIL, key, 0, IndexCursor.START)
                .thenApply(r -> (Integer) r[0] == ReturnData.FOUND);
    }

    /** Whether this node itself was given the Email packet: in a small network each node is. */
    public boolean isHere(Bytes32 key) {
        return dht.storage().email(key) != null;
    }

    /** Asks the storage nodes directly whether one of them has it. */
    public CompletableFuture<Boolean> isElsewhere(Bytes32 key) {
        return dht.isElsewhere(key);
    }
}
