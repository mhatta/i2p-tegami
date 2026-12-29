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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.dht.DhtNode;
import i2p.tegami.dht.MailNetwork;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.Mailboxes;
import i2p.tegami.protocol.ProofOfWork;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.comm.IndexDeleteRequest;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.DeletionInfo;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.IndexCursor;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.transport.sim.NetworkConditions;

/**
 * What single hostile nodes and correspondents could do before 0.2.0
 * (audit of December 2026), and no longer can.
 */
class HostileNodesTest {
    @TempDir
    Path tmp;

    /** A network whose operations a test can interfere with. */
    static class Net implements MailNetwork {
        final MailNetwork n;

        Net(MailNetwork n) {
            this.n = n;
        }

        @Override
        public CompletableFuture<DhtNode.StoreResult> store(DataPacket p) {
            return n.store(p);
        }

        @Override
        public CompletableFuture<Optional<KeyBundle>> retrieveBundle(Bytes32 bkey) {
            return n.retrieveBundle(bkey);
        }

        @Override
        public CompletableFuture<Optional<i2p.tegami.protocol.data.Succession>> retrieveSuccession(Bytes32 bkey, Bytes32 hc) {
            return n.retrieveSuccession(bkey, hc);
        }

        @Override
        public CompletableFuture<DhtNode.Located<EmailPacket>> retrieveEmailAt(Bytes32 key) {
            return n.retrieveEmailAt(key);
        }

        @Override
        public CompletableFuture<DhtNode.IndexPage> retrieveIndex(Bytes32 mbx, int minPow, IndexCursor after) {
            return n.retrieveIndex(mbx, minPow, after);
        }

        @Override
        public CompletableFuture<Integer> deleteEmail(Bytes32 key, Bytes32 da, List<I2PDestination> nodes) {
            return n.deleteEmail(key, da, nodes);
        }

        @Override
        public CompletableFuture<Integer> deleteIndexEntries(Bytes32 mbx, List<IndexDeleteRequest.Item> items) {
            return n.deleteIndexEntries(mbx, items);
        }

        @Override
        public CompletableFuture<Optional<DeletionInfo.Entry>> queryDeletion(Bytes32 key, Bytes32 dv) {
            return n.queryDeletion(key, dv);
        }
    }

    MailNet net = new MailNet(NetworkConditions.PERFECT, 5, 8, MailConfig.DEFAULT);

    MailClient client(String name, int node, UnaryOperator<MailNetwork> around) throws Exception {
        LocalStore s = LocalStore.create(tmp.resolve(name), MailNet.PASSWORD, LocalStoreTest.cheap(), MailNet.R);
        return new MailClient(around.apply(net.nodes.get(node)), net.scheduler, s, net.config, MailNet.P, MailNet.R);
    }

    /** Between the store of an Email packet, which hostile nodes see, and that of its Index entry. */
    interface Meanwhile {
        void see(EmailPacket e);
    }

    MailClient senderWatched(Meanwhile m) throws Exception {
        return client("alice", 0, n -> new Net(n) {
            @Override
            public CompletableFuture<DhtNode.StoreResult> store(DataPacket p) {
                return n.store(p).thenApply(r -> {
                    if (p instanceof EmailPacket e) {
                        m.see(e);
                    }
                    return r;
                });
            }
        });
    }

    void onEveryNode(DataPacket p) {
        for (DhtNode d : net.nodes) {
            d.storage().store(p, net.scheduler.now());
        }
    }

    static byte[] mail(String body) {
        return ("Subject: s\r\n\r\n" + body).getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void anEntryWithTooLittleWorkDoesNotKeepOutTheRealOne() throws Exception {
        MailClient bob = net.client(tmp.resolve("bob"), 1);
        Identity b = bob.createIdentity("Bob");
        net.await(bob.publishBundle(b));
        Bytes32 mbx = Mailboxes.pub(b.ah(), Protocol.epoch(net.scheduler.now()));
        MailClient alice = senderWatched(e -> onEveryNode(IndexPacket.forStore(mbx, e.key(), e.dv(),
                ProofOfWork.compute(mbx, e.key(), Protocol.POW_FLOOR))));
        net.await(alice.send(null, b.address(), mail("one"), false));
        assertEquals(1, net.await(bob.poll(b)).size());
    }

    @Test
    void anEntryAboutToExpireDoesNotKeepOutTheRealOne() throws Exception {
        MailClient bob = net.client(tmp.resolve("bob"), 1);
        Identity b = bob.createIdentity("Bob");
        net.await(bob.publishBundle(b));
        Bytes32 mbx = Mailboxes.pub(b.ah(), Protocol.epoch(net.scheduler.now()));
        long old = net.scheduler.now() - Protocol.RETENTION.toMillis() + 60_000;
        MailClient alice = senderWatched(e -> onEveryNode(new IndexPacket(mbx, List.of(new IndexPacket.Entry(e.key(),
                e.dv(), old, ProofOfWork.compute(mbx, e.key(), MailConfig.DEFAULT.bundlePow()))))));
        net.await(alice.send(null, b.address(), mail("one"), false));
        for (DhtNode d : net.nodes) {
            d.storage().expire(net.scheduler.now() + 3_600_000);
        }
        assertEquals(1, net.await(bob.poll(b)).size());
    }

    @Test
    void aDeletionOfSomethingElseDoesNotKeepOutMail() throws Exception {
        MailClient bob = net.client(tmp.resolve("bob"), 1);
        Identity b = bob.createIdentity("Bob");
        net.await(bob.publishBundle(b));
        Bytes32 other = Bytes32.random(MailNet.R);
        MailClient alice = senderWatched(e -> {
            // an entry of the attacker's own with the same KEY, which he then deletes
            Bytes32 da = Bytes32.random(MailNet.R);
            onEveryNode(IndexPacket.forStore(other, e.key(), EmailPacket.dvOf(da),
                    ProofOfWork.compute(other, e.key(), Protocol.POW_FLOOR)));
            for (DhtNode d : net.nodes) {
                d.storage().deleteIndexEntries(other, List.of(new IndexDeleteRequest.Item(e.key(), da)),
                        net.scheduler.now());
            }
        });
        net.await(alice.send(null, b.address(), mail("one"), false));
        assertEquals(1, net.await(bob.poll(b)).size());
    }

    @Test
    void aForgedTimeDoesNotMakeMailCountAsLost() throws Exception {
        boolean[] lose = {true};
        MailClient bob = client("bob", 1, n -> new Net(n) {
            @Override
            public CompletableFuture<DhtNode.IndexPage> retrieveIndex(Bytes32 mbx, int minPow, IndexCursor after) {
                return n.retrieveIndex(mbx, minPow, after).thenApply(p -> new DhtNode.IndexPage(p.entries().stream()
                        .map(e -> new IndexPacket.Entry(e.key(), e.dv(), 1, e.pow())).toList(), p.next()));
            }

            @Override
            public CompletableFuture<DhtNode.Located<EmailPacket>> retrieveEmailAt(Bytes32 key) {
                return lose[0] ? CompletableFuture.completedFuture(new DhtNode.Located<>(Optional.empty(), List.of()))
                        : n.retrieveEmailAt(key);
            }
        });
        Identity b = bob.createIdentity("Bob");
        net.await(bob.publishBundle(b));
        net.await(net.client(tmp.resolve("alice"), 0).send(null, b.address(), mail("one"), false));
        net.await(bob.poll(b));
        lose[0] = false;
        assertEquals(1, net.await(bob.poll(b)).size());
    }

    /** Whoever holds the nodes around BKEY hides the bundle, or shows an old one. */
    @Test
    void aHiddenBundleDoesNotStopCorrespondents() throws Exception {
        boolean[] hidden = {false};
        KeyBundle[] shown = {null};
        MailClient alice = client("alice", 0, n -> new Net(n) {
            @Override
            public CompletableFuture<Optional<KeyBundle>> retrieveBundle(Bytes32 bkey) {
                return hidden[0] ? CompletableFuture.completedFuture(Optional.ofNullable(shown[0]))
                        : n.retrieveBundle(bkey);
            }
        });
        MailClient bob = net.client(tmp.resolve("bob"), 1);
        Identity a = alice.createIdentity("Alice");
        Identity b = bob.createIdentity("Bob");
        net.await(bob.publishBundle(b));
        net.await(alice.send(a, b.address(), mail("one"), true));
        hidden[0] = true;
        net.run(3 * 86_400_000L);
        net.await(alice.send(a, b.address(), mail("two"), true));
        long now = net.scheduler.now();
        shown[0] = KeyBundle.create(b.signingKey(), b.reserveKey().hash(), b.newestKey().publicKey(), now - 20 * 86_400_000L,
                now + 86_400_000L, 0, MailNet.R);
        net.await(alice.send(a, b.address(), mail("three"), true));
        assertTrue(shown[0].from() < alice.contact(a, b.address()).bundle.from(), "the newer one is kept");
        assertEquals(3, net.await(bob.poll(b)).size(), "also what came days before the first poll");

        // but not beyond its validity
        shown[0] = null;
        net.run(28 * 86_400_000L);
        assertNotNull(net.failure(alice.send(a, b.address(), mail("four"), true)));
    }

    @Test
    void aBundleCannotAskForEndlessWork() throws Exception {
        MailClient mallory = net.client(tmp.resolve("mallory"), 1);
        Identity m = mallory.createIdentity("Mallory");
        net.run(1);
        m.changePow(60, net.config, net.scheduler.now(), MailNet.R);
        net.await(mallory.publishBundle(m));
        MailClient alice = net.client(tmp.resolve("alice"), 0);
        Throwable t = assertTimeoutPreemptively(Duration.ofSeconds(30),
                () -> net.failure(alice.send(null, m.address(), mail("one"), false)));
        assertNotNull(t);
        assertTrue(t.getMessage().contains("proof of work"), t.getMessage());
    }

    @Test
    void anonymousMailCarriesNothingOfTheSender() throws Exception {
        MailClient bob = net.client(tmp.resolve("bob"), 1);
        MailClient alice = net.client(tmp.resolve("alice"), 0);
        Identity a = alice.createIdentity("Alice");
        Identity b = bob.createIdentity("Bob");
        net.await(alice.publishBundle(a));
        net.await(bob.publishBundle(b));
        net.await(bob.send(b, a.address(), mail("write to me here"), true)); // now Alice has Bob's private mailbox for her
        assertEquals(1, net.await(alice.poll(a)).size());
        byte[] msg = ("From: \"Alice\" <" + a.address().toMailAddress() + ">\r\nReferences: <x@tegami>\r\n"
                + "In-Reply-To: <x@tegami>\r\nSubject: s\r\n\r\nguess who").getBytes(StandardCharsets.UTF_8);
        MailClient.SendResult r = net.await(alice.send(a, b.address(), msg, false));
        assertFalse(r.privateMailbox(), "only Alice knows that mailbox");
        String raw = new String(HeaderFilter.outgoing(msg, Bytes32.random(MailNet.R), 0, false), StandardCharsets.UTF_8);
        assertFalse(raw.contains("tg1") || raw.contains("Alice") || raw.contains("x@tegami"), raw);
        assertEquals(1, net.await(bob.poll(b)).size());
    }

    @Test
    void junkInAMailboxIsLookedUpOnceNotAtEveryPoll() throws Exception {
        int[] lookups = {0};
        MailClient bob = client("bob", 1, n -> new Net(n) {
            @Override
            public CompletableFuture<DhtNode.Located<EmailPacket>> retrieveEmailAt(Bytes32 key) {
                lookups[0]++;
                return n.retrieveEmailAt(key);
            }
        });
        Identity b = bob.createIdentity("Bob");
        net.await(bob.publishBundle(b));
        Bytes32 mbx = Mailboxes.pub(b.ah(), Protocol.epoch(net.scheduler.now()));
        for (int i = 0; i < 50; i++) {
            Bytes32 k = Bytes32.random(MailNet.R);
            onEveryNode(IndexPacket.forStore(mbx, k, Bytes32.random(MailNet.R), ProofOfWork.compute(mbx, k, MailConfig.DEFAULT.bundlePow())));
        }
        for (int i = 0; i < 6; i++) {
            net.await(bob.poll(b));
            net.run(5 * 60_000);
        }
        assertTrue(lookups[0] <= 200, "lookups " + lookups[0]);
    }

    @Test
    void aPublicMailboxTakesNoMoreFragmentsThanTheProtocolAllows() throws Exception {
        MailClient bob = net.client(tmp.resolve("bob"), 1);
        Identity b = bob.createIdentity("Bob");
        net.await(bob.publishBundle(b));
        Bytes32 mbx = Mailboxes.pub(b.ah(), Protocol.epoch(net.scheduler.now()));
        i2p.tegami.protocol.data.Fragment f = new i2p.tegami.protocol.data.Fragment(Bytes32.random(MailNet.R),
                Bytes32.random(MailNet.R), 5, MailNet.P.pubMaxFragments() + 1, null, 0, new byte[100]);
        EmailPacket e = EmailPacket.seal(f, b.bundle(MailNet.R).kemPublicKey(), MailNet.P, MailNet.R)
                .withWork(Protocol.POW_FLOOR);
        onEveryNode(e);
        onEveryNode(IndexPacket.forStore(mbx, e.key(), e.dv(), ProofOfWork.compute(mbx, e.key(), MailConfig.DEFAULT.bundlePow())));
        net.await(bob.poll(b));
        LocalStore s = LocalStore.open(tmp.resolve("bob"), MailNet.PASSWORD, MailNet.R);
        assertEquals(List.of(), s.list("pending"));
        s.close();
    }

    /** The last part of a long mail is not waited for longer each time it is not found (0.5.1: 10 minutes, 20, 40). */
    @Test
    void aPartThatIsMissingInAPrivateMailboxIsLookedForAtEveryPoll() throws Exception {
        boolean[] hidden = {false};
        Bytes32[] one = {null};
        MailClient alice = client("alice", 0, n -> n);
        MailClient bob = client("bob", 1, n -> new Net(n) {
            @Override
            public CompletableFuture<DhtNode.Located<EmailPacket>> retrieveEmailAt(Bytes32 key) {
                if (hidden[0] && (one[0] == null || one[0].equals(key))) {
                    one[0] = key;
                    return CompletableFuture.completedFuture(new DhtNode.Located<>(Optional.empty(), List.of()));
                }
                return n.retrieveEmailAt(key);
            }
        });
        Identity a = alice.createIdentity("Alice");
        Identity b = bob.createIdentity("Bob");
        net.await(alice.publishBundle(a));
        net.await(bob.publishBundle(b));
        net.await(bob.send(b, a.address(), GateATest.text("hello", "x"), true));
        assertEquals(1, net.await(alice.poll(a)).size());
        assertTrue(net.await(alice.send(a, b.address(), GateATest.withAttachment("Alice", MessageCodecTest.random(60_000)), true))
                .privateMailbox());
        hidden[0] = true;
        for (int i = 0; i < 10; i++) {
            assertEquals(0, net.await(bob.poll(b, true)).size());
            net.run(120_000);
        }
        hidden[0] = false;
        assertEquals(1, net.await(bob.poll(b, true)).size(), "at the next poll, not in some hours");
    }
}
