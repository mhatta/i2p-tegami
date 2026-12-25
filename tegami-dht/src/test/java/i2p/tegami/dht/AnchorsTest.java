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

import static i2p.tegami.dht.TestPackets.R;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.comm.DeletionQuery;
import i2p.tegami.protocol.comm.IndexDeleteRequest;
import i2p.tegami.protocol.comm.RetrieveRequest;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.protocol.comm.StoreRequest;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.transport.Reply;
import i2p.tegami.transport.sim.NetworkConditions;

/** A key whose closest nodes are all an attacker's (spec 6.8, 10). */
class AnchorsTest {
    private static final int K = DhtConfig.DEFAULT.k();

    private final SimDht sim = new SimDht(NetworkConditions.PERFECT, 77, DhtConfig.DEFAULT);
    private final List<I2PDestination> builtins = new ArrayList<>();

    private SimDht.Node user;

    private void network() {
        SimDht.Node first = sim.add();
        for (int i = 1; i < 60; i++) {
            sim.join(List.of(first.destination()));
        }
        sim.await(first.dht().bootstrap(List.of(sim.nodes.get(1).destination())));
        // far from every key whose ID begins with a zero bit, as is the user
        for (SimDht.Node n : sim.nodes) {
            if (n.destination().nodeId().bytes()[0] < 0) {
                if (builtins.size() < 3) {
                    builtins.add(n.destination());
                } else {
                    user = n;
                }
            }
        }
    }

    /** Whether the attacker can have all nodes that are close to {@code key}. */
    private boolean attackable(Bytes32 key) {
        List<I2PDestination> c = sim.trueClosest(key, K);
        return !c.contains(user.destination()) && c.stream().noneMatch(builtins::contains);
    }

    /** These nodes say that they stored what they threw away, and that they have nothing. */
    private void turn(List<I2PDestination> closest) {
        for (SimDht.Node n : sim.nodes) {
            if (closest.contains(n.destination())) {
                n.messenger().setRequestHandler((from, req) -> {
                    if (req instanceof StoreRequest || req instanceof IndexDeleteRequest) {
                        return Reply.of(Status.SUCCESS);
                    }
                    return req instanceof RetrieveRequest || req instanceof DeletionQuery
                            ? Reply.of(Status.NO_DATA) : n.dht().handle(from, req);
                });
            }
        }
    }

    @Test
    void whatIsStoredAroundAnAttackerIsStillFound() {
        network();
        TestPackets.Mail mail = TestPackets.mail();
        while (!attackable(mail.key())) {
            mail = TestPackets.mail();
        }
        turn(sim.trueClosest(mail.key(), K));

        assertTrue(sim.await(user.dht().store(mail.packet())).ok(), "the attacker says so");
        sim.run(60_000);
        assertFalse(sim.await(user.dht().retrieveEmail(mail.key())).isPresent(), "lost without anchors");

        for (SimDht.Node n : sim.nodes) {
            n.dht().setAnchors(builtins);
        }
        sim.run(120_000);
        assertTrue(sim.await(user.dht().store(mail.packet())).ok());
        sim.run(60_000);
        long asked = sim.scheduler.now();
        assertEquals(Optional.of(mail.key()), sim.await(user.dht().retrieveEmail(mail.key())).map(e -> e.key()));
        assertTrue(sim.scheduler.now() - asked < 30_000, "an anchor is among the first asked");

        // an Index, and deletion
        Bytes32 mbx = Bytes32.random(R);
        while (!attackable(mbx)) {
            mbx = Bytes32.random(R);
        }
        turn(sim.trueClosest(mbx, K));
        sim.await(user.dht().store(mail.entry(mbx)));
        sim.run(60_000);
        List<IndexPacket.Entry> got = sim.await(user.dht().retrieveIndex(mbx));
        assertEquals(List.of(mail.key()), got.stream().map(IndexPacket.Entry::key).toList());
        sim.await(user.dht().deleteEmail(mail.key(), mail.da()));
        sim.await(user.dht().deleteIndexEntries(mbx, List.of(new IndexDeleteRequest.Item(mail.key(), mail.da()))));
        sim.run(60_000);
        assertTrue(sim.await(user.dht().queryDeletion(mail.key(), mail.packet().dv())).isPresent());
        assertEquals(List.of(), sim.await(user.dht().retrieveIndex(mbx)));
    }

    /** Built-in nodes that are away neither stop a store nor make it wait. */
    @Test
    void anchorsMayBeAway() {
        network();
        List<I2PDestination> away = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            away.add(TestPackets.destination(new java.util.Random(i)));
        }
        user.dht().setAnchors(away);
        TestPackets.Mail mail = TestPackets.mail();
        long t = sim.scheduler.now();
        assertTrue(sim.await(user.dht().store(mail.packet())).ok());
        assertTrue(sim.scheduler.now() - t < 10_000);
        assertTrue(sim.await(user.dht().retrieveEmail(mail.key())).isPresent());
    }
}
