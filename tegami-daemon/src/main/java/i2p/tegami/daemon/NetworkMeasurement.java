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

package i2p.tegami.daemon;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;

import i2p.tegami.crypto.XWing;
import i2p.tegami.dht.DhtNode;
import i2p.tegami.dht.MailNetwork;
import i2p.tegami.dht.Node;
import i2p.tegami.dht.Peer;
import i2p.tegami.dht.Probe;
import i2p.tegami.dht.RelayedNetwork;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.ProofOfWork;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.comm.IndexDeleteRequest;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.Fragment;
import i2p.tegami.protocol.data.IndexPacket;

/**
 * How the network that is in use does: a node of its own joins it, and
 * stores, fetches and deletes made-up packets, one after the other, directly and
 * through relays. It never touches the mail of anybody; it deletes
 * what it stored, and does not relay, since it is gone after an hour.
 *
 * <pre>
 * joined          until the first nodes had answered
 * relays-known    until there were enough relays for the longest path measured
 * ask             one question and its answer; the variant is always "direct"
 * lookup          the search for the 20 nodes closest to a random key
 * store, fetch    of one Email packet, directly at the storage nodes
 * relay-taken     until the first of N relays had taken a store
 * relay-store     until the packet was at the storage nodes after that; tried once, not again
 * relay-fetch     a fetch through N relays there and N back; tried once
 * mail-store      a store as the mail programs do it: through 2 relays, looked after, and tried again by the mail layer only
 * mail-fetch      a fetch as they do it, through others if it takes long
 * mail-index      as mail-store, for the entry of an Index
 * #peers, #nodes, #relays   peers known, nodes in the network by estimate, relays known
 * </pre>
 */
final class NetworkMeasurement {
    private static final Logger LOG = Logger.getLogger(NetworkMeasurement.class.getName());
    private static final ProtocolParams P = ProtocolParams.DEFAULT;
    private static final long MINUTE = 60_000L;
    /** How long a stored packet is waited for: the relays wait up to 5 s each, and a store takes some more. */
    private static final long ARRIVAL_MILLIS = 90_000L;
    private static final int ASKED = 5;

    private final Node node;
    private final DhtNode dht;
    private final Probe probe;
    private final MailNetwork mail;
    private final Clock clock;
    private final Samples out;
    private final SecureRandom random = new SecureRandom();
    private final byte[] kem = XWing.generateKeyPair(random).publicKey();
    private final List<Made> made = new ArrayList<>();

    private record Made(EmailPacket packet, Bytes32 da) {
    }

    NetworkMeasurement(Node node, Clock clock, Samples out) {
        this.node = node;
        this.dht = node.dht();
        this.probe = new Probe(dht, node.relays());
        probe.countAnswers();
        this.mail = new RelayedNetwork(dht, node.relays(), () -> false);
        this.clock = clock;
        this.out = out;
    }

    /**
     * Waits until the node knows others, and as many relays as {@code hops} each way need.
     *
     * @return false if nobody answered
     */
    boolean join(int hops) throws IOException, InterruptedException {
        long t = clock.now();
        node.run();
        boolean joined = clock.until(() -> dht.routingTable().size() > 0, 15 * MINUTE);
        took("joined", "direct", joined, t);
        if (joined) {
            boolean ready = clock.until(() -> probe.ready(hops), 15 * MINUTE);
            took("relays-known", hops, ready, t);
        }
        return joined;
    }

    /** Does without these nodes, by their {@code .b32.i2p} names; before {@link #join}. */
    NetworkMeasurement leaveOut(List<String> names) {
        probe.leaveOut(names);
        return this;
    }

    /** Those that were come across; the other names may be wrong. */
    java.util.Set<String> metLeftOut() {
        return probe.metLeftOut();
    }

    /** No answer comes through tunnels so soon: the nearest other router is further away. */
    static final long SAME_ROUTER_MILLIS = 30;
    private final java.util.Set<String> near = new java.util.LinkedHashSet<>();

    /** Notes a node that answered too soon to be elsewhere. */
    void answered(String name, long ms) {
        if (ms < SAME_ROUTER_MILLIS && near.add(name)) {
            System.err.println(name + " answered after " + ms + " ms, so it is on the same router, and makes the results"
                    + " too good. Leave it out with --leave-out.");
        }
    }

    /** The nodes that are on the same router, by what they took. */
    java.util.Set<String> near() {
        return near;
    }

    /**
     * What each node answered of all it was asked, the worst first. Only for
     * the screen: it has the names, which no report and no file has.
     *
     * @param builtin the names of the built-in nodes, as in their list
     */
    String nodes(List<String> builtin) {
        List<Probe.Answered> all = new ArrayList<>(probe.answers());
        all.sort(java.util.Comparator.comparingDouble(a -> (double) a.times().size() / a.asked()));
        StringBuilder b = new StringBuilder("What each node answered (not in the report):\n");
        for (Probe.Answered a : all) {
            List<Long> t = new ArrayList<>(a.times());
            Collections.sort(t);
            int i = builtin.indexOf(a.name());
            b.append(String.format(java.util.Locale.ROOT, "  %s  %4d of %4d (%3d %%)  median %s%s%n", a.name(), t.size(), a.asked(),
                    100 * t.size() / a.asked(), t.isEmpty() ? "-" : Report.seconds(t.get(t.size() / 2)),
                    i < 0 ? "" : "  built-in " + (i + 1)));
        }
        return b.toString();
    }

    private void took(String what, Object variant, boolean ok, long since) throws IOException {
        long ms = clock.now() - since;
        out.add(clock.now(), what, variant, ok, ms);
        LOG.log(Level.INFO, what + " " + variant + ": " + (ok ? Report.seconds(ms) : "failed after " + Report.seconds(ms)));
    }

    private Made made() {
        Bytes32 da = Bytes32.random(random);
        Fragment f = new Fragment(Bytes32.random(random), da, 1, 2, null, 0, Sessions.random(random, 1000));
        Made m = new Made(EmailPacket.seal(f, kem, P, random).withWork(Protocol.POW_FLOOR), da);
        made.add(m);
        return m;
    }

    /** One of everything, through each number of {@code hops}. */
    void round(List<Integer> hops) throws IOException, InterruptedException {
        out.add(clock.now(), "#peers", "", true, dht.routingTable().size());
        out.add(clock.now(), "#nodes", "", true, Math.round(dht.networkSize()));
        out.add(clock.now(), "#relays", "", true, node.relays().known());

        List<Peer> peers = new ArrayList<>(dht.routingTable().peers());
        Collections.shuffle(peers, random);
        for (Peer p : peers.subList(0, Math.min(ASKED, peers.size()))) {
            long t = clock.now();
            boolean answer = Boolean.TRUE.equals(clock.await(probe.ask(p.destination()), 2 * MINUTE));
            long ms = clock.now() - t;
            took("ask", "direct", answer, t);
            if (answer) {
                answered(p.destination().b32(), ms);
            }
        }
        long t = clock.now();
        List<I2PDestination> found = clock.await(dht.findClosest(Bytes32.random(random)), 6 * MINUTE);
        took("lookup", "direct", found != null, t);

        Made there = made();
        t = clock.now();
        DhtNode.StoreResult s = clock.await(dht.store(there.packet()), 6 * MINUTE);
        took("store", "direct", s != null && s.ok(), t);
        t = clock.now();
        boolean fetched = Boolean.TRUE.equals(clock.await(probe.isElsewhere(there.packet().key()), 6 * MINUTE));
        took("fetch", "direct", fetched, t);

        for (int n : hops) {
            if (!probe.ready(n)) {
                LOG.log(Level.INFO, "too few relays for " + n + " each way");
                continue;
            }
            through(n);
            if (fetched) {
                t = clock.now();
                took("relay-fetch", n, Boolean.TRUE.equals(clock.await(probe.fetch(there.packet().key(), n), 3 * MINUTE)), t);
            }
        }
        if (node.relays().ready()) {
            asMail();
        }
        clean();
    }

    /** One store through {@code n} relays. */
    private void through(int n) throws IOException, InterruptedException {
        Made m = made();
        Bytes32 key = m.packet().key();
        long t = clock.now();
        CompletableFuture<Void> sent = probe.store(m.packet(), n);
        boolean taken = clock.until(sent::isDone, 3 * MINUTE) && !sent.isCompletedExceptionally();
        took("relay-taken", n, taken, t);
        // even if the first relay seems not to have taken it: perhaps only its answer was lost
        boolean here = clock.until(() -> probe.isHere(key), ARRIVAL_MILLIS / 3);
        boolean arrived = here;
        long at = clock.now();
        while (!arrived && clock.now() - t < ARRIVAL_MILLIS) {
            at = clock.now(); // when it was asked for, not when that was answered
            arrived = probe.isHere(key) || Boolean.TRUE.equals(clock.await(probe.isElsewhere(key), 2 * MINUTE));
        }
        out.add(clock.now(), "relay-store", n, arrived, (arrived ? at : clock.now()) - t);
        LOG.log(Level.INFO, "relay-store " + n + ": " + (arrived ? Report.seconds(at - t) : "lost"));
    }

    /** What a mail program does for one fragment, and what the recipient's does. */
    private void asMail() throws IOException, InterruptedException {
        int n = node.relays().settings().sendHops();
        Made m = made();
        Bytes32 key = m.packet().key();
        long t = clock.now();
        DhtNode.StoreResult s = clock.await(mail.store(m.packet()), 10 * MINUTE);
        boolean stored = s != null && s.ok();
        took("mail-store", n, stored, t);
        if (stored) {
            t = clock.now();
            DhtNode.Located<EmailPacket> got = clock.await(mail.retrieveEmailAt(key), 5 * MINUTE);
            took("mail-fetch", n, got != null && got.value().isPresent(), t);
        }
        Bytes32 mbx = Bytes32.random(random);
        t = clock.now();
        s = clock.await(mail.store(IndexPacket.forStore(mbx, key, m.packet().dv(),
                ProofOfWork.compute(mbx, key, Protocol.POW_FLOOR))), 10 * MINUTE);
        took("mail-index", n, s != null && s.ok(), t);
        clock.await(dht.deleteIndexEntries(mbx, List.of(new IndexDeleteRequest.Item(key, m.da()))), 2 * MINUTE);
    }

    /** Takes what was stored off the network again. */
    void clean() throws InterruptedException {
        for (Made m : made) {
            clock.await(dht.deleteEmail(m.packet().key(), m.da()), 2 * MINUTE);
        }
        made.clear();
    }
}
