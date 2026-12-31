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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.dht.DhtConfig;
import i2p.tegami.dht.MailNetwork;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.Mailboxes;
import i2p.tegami.protocol.ProofOfWork;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.Fragment;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.transport.sim.NetworkConditions;

/**
 * Gate A (implementation plan, section 4): on a simulated network, signed and
 * anonymous mail, public and private mailboxes, and mail with attachments
 * are sent, received and deleted.
 */
class GateATest {
    static final long HOUR = 3_600_000L;
    static final long DAY = 24 * HOUR;

    @TempDir
    Path tmp;

    static byte[] text(String subject, String body) {
        return ("From: someone <whoever@example>\r\nTo: x\r\nBcc: hidden@example\r\nSubject: " + subject
                + "\r\nX-Mailer: test\r\n\r\n" + body).getBytes(StandardCharsets.UTF_8);
    }

    /** A MIME mail with one binary attachment of {@code n} random bytes. */
    static byte[] withAttachment(String from, byte[] attachment) {
        String b64 = Base64.getMimeEncoder().encodeToString(attachment);
        String s = "From: " + from + "\r\nSubject: files\r\nMIME-Version: 1.0\r\n"
                + "Content-Type: multipart/mixed; boundary=\"b\"\r\n\r\n--b\r\nContent-Type: text/plain\r\n\r\n"
                + "see attached\r\n--b\r\nContent-Type: application/octet-stream\r\n"
                + "Content-Transfer-Encoding: base64\r\n\r\n" + b64 + "\r\n--b--\r\n";
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    static byte[] attachmentOf(ReceivedMessage m) {
        String s = m.text();
        int start = s.indexOf("base64\r\n\r\n") + "base64\r\n\r\n".length();
        int end = s.indexOf("\r\n--b--");
        return Base64.getMimeDecoder().decode(s.substring(start, end));
    }

    static String header(ReceivedMessage m, String name) {
        return HeaderFilter.parse(m.message()).get(name);
    }

    @Test
    void gateA() throws Exception {
        MailNet net = new MailNet(NetworkConditions.I2P_LIKE, 21, 20, MailConfig.DEFAULT);
        MailClient alice = net.client(tmp.resolve("alice"), 0);
        MailClient bob = net.client(tmp.resolve("bob"), 1);
        MailClient carol = net.client(tmp.resolve("carol"), 2);
        Identity a = alice.createIdentity("Alice");
        Identity b = bob.createIdentity("Bob");
        carol.createIdentity("Carol");
        net.await(alice.publishBundle(a));
        net.await(bob.publishBundle(b));

        // 1. anonymous mail to the public mailbox, with Bob's proof of work
        MailClient.SendResult r1 = net.await(carol.send(null, b.address(), text("hello", "anon body"), false));
        assertFalse(r1.privateMailbox());
        List<ReceivedMessage> got = net.await(bob.poll(b));
        assertEquals(1, got.size());
        ReceivedMessage m1 = got.get(0);
        assertNull(m1.signer());
        assertNull(header(m1, "From"), "anonymous: no From");
        assertNull(header(m1, "Bcc"));
        assertNull(header(m1, "X-Mailer"));
        assertEquals("hello", header(m1, "Subject"));
        assertTrue(m1.text().endsWith("anon body"));

        // 2. signed mail with a 40 KB attachment, to the public mailbox
        byte[] small = MessageCodecTest.random(40_000);
        MailClient.SendResult r2 = net.await(alice.send(a, b.address(),
                withAttachment("Alice <alice@example>", small), true));
        assertFalse(r2.privateMailbox());
        assertTrue(r2.fragments() > 1 && r2.fragments() <= 16, "fragments: " + r2.fragments());
        got = net.await(bob.poll(b));
        assertEquals(1, got.size());
        ReceivedMessage m2 = got.get(0);
        assertEquals(a.address(), m2.signer());
        assertEquals("Alice <" + a.address().toMailAddress() + ">", header(m2, "From"));
        assertArrayEquals(small, attachmentOf(m2));
        assertNotNull(bob.contact(b, a.address()).theirPair, "Alice offered a private mailbox");

        // 3. Bob's signed reply goes to Alice's private mailbox
        MailClient.SendResult r3 = net.await(bob.send(b, a.address(), text("Re: files", "thanks"), true));
        assertTrue(r3.privateMailbox());
        got = net.await(alice.poll(a));
        assertEquals(1, got.size());
        assertEquals(b.address(), got.get(0).signer());
        assertTrue(alice.contact(a, b.address()).usesPrivateMailbox(net.config, net.scheduler.now()));

        // 4. a 300 KB attachment: too large for a public mailbox, fine for a private one
        byte[] big = MessageCodecTest.random(300_000);
        java.util.concurrent.CompletableFuture<MailClient.SendResult> refused =
                carol.send(null, b.address(), withAttachment("c", big), false);
        assertTrue(refused.isCompletedExceptionally(), "refused at once, before any lookup");
        Throwable tooBig = net.failure(refused);
        MessageTooLargeException e = assertInstanceOf(MessageTooLargeException.class, tooBig);
        assertEquals(i2p.tegami.protocol.ProtocolParams.DEFAULT.pubMaxFragments(), e.allowed());
        assertTrue(e.needed() > e.allowed());
        MailClient.SendResult r4 = net.await(alice.send(a, b.address(), withAttachment("Alice <a>", big), true));
        assertTrue(r4.privateMailbox());
        assertTrue(r4.fragments() > 16, "fragments: " + r4.fragments());
        System.out.println("gate A: " + r4.fragments() + " fragments stored in " + net.lastWait / 1000
                + " s of virtual time");
        got = net.await(bob.poll(b));
        System.out.println("gate A: " + r4.fragments() + " fragments received in " + net.lastWait / 1000
                + " s of virtual time");
        assertEquals(1, got.size());
        assertArrayEquals(big, attachmentOf(got.get(0)));

        // 5. everything received was deleted from the DHT
        net.run(2 * HOUR);
        assertArrayEquals(new int[] {0, 0}, net.dhtMail(), "Email packets and Index entries left");
        assertEquals(0, net.await(bob.poll(b)).size(), "nothing comes twice");

        // 6. the mail and the state survive a restart, and stay encrypted on disk
        assertEquals(3, bob.messageIds(b).size());
        bob.close();
        MailClient bob2 = net.reopen(tmp.resolve("bob"), 1);
        Identity b2 = bob2.identities().get(0);
        assertEquals(b.address(), b2.address());
        assertEquals(3, bob2.messages(b2).size());
        List<Bytes32> ids = bob2.messageIds(b2);
        assertEquals(3, ids.size());
        for (ReceivedMessage m : bob2.messages(b2)) {
            assertTrue(ids.contains(m.msid()));
            assertArrayEquals(m.message(), bob2.message(b2, m.msid()).message());
        }
        assertNull(bob2.message(b2, Bytes32.random(new java.security.SecureRandom())));
        assertNotNull(bob2.contact(b2, a.address()).theirPair);
        byte[] onDisk = java.nio.file.Files.readAllBytes(tmp.resolve("bob").resolve(LocalStore.STATE));
        assertFalse(new String(onDisk, StandardCharsets.ISO_8859_1).contains("Bob"));
    }

    @Test
    void mailForAnOldKeyStillOpensAfterRotation() throws Exception {
        DhtConfig slow = DhtConfig.DEFAULT.withReplicateInterval(Duration.ofHours(12), Duration.ofHours(1));
        MailNet net = new MailNet(NetworkConditions.PERFECT, 22, 12, MailConfig.DEFAULT, slow);
        MailClient alice = net.client(tmp.resolve("alice"), 0);
        MailClient bob = net.client(tmp.resolve("bob"), 1);
        Identity a = alice.createIdentity("Alice");
        Identity b = bob.createIdentity("Bob");
        bob.start(null); // hourly maintenance: publishes now, rotates later
        net.run(HOUR);
        assertEquals(0, net.await(bob.poll(b)).size());
        byte[] firstKey = b.newestKey().kemId();

        net.await(alice.send(a, b.address(), text("early", "sealed for the first key"), true));
        net.run(25 * DAY); // Bob rotates on day 23 and publishes the new bundle
        assertEquals(2, b.keys().size());
        net.await(alice.send(a, b.address(), text("late", "sealed for the second key"), true));

        List<ReceivedMessage> got = net.await(bob.poll(b));
        assertEquals(2, got.size(), "both, one from 25 days ago");
        KeyBundle current = net.await(net.nodes.get(5).retrieveBundle(KeyBundle.bkey(b.address().hash())))
                .orElseThrow();
        assertFalse(java.util.Arrays.equals(firstKey, current.kemId()), "the DHT has the new bundle");
    }

    @Test
    void identitiesCanBeRenamedAndDeleted() throws Exception {
        MailNet net = new MailNet(NetworkConditions.PERFECT, 24, 8, MailConfig.DEFAULT.withPow(4, 0));
        MailClient alice = net.client(tmp.resolve("alice"), 0);
        MailClient bob = net.client(tmp.resolve("bob"), 1);
        Identity a = alice.createIdentity("Alice");
        Identity b = bob.createIdentity("Bob");
        Identity work = bob.createIdentity("Work");
        net.await(bob.publishBundle(b));
        net.await(bob.publishBundle(work));
        net.await(alice.send(a, b.address(), text("to bob", "one"), true));
        net.await(alice.send(a, work.address(), text("to work", "two"), true));
        assertEquals(1, net.await(bob.poll(b)).size());
        assertEquals(1, net.await(bob.poll(work)).size());

        bob.renameIdentity(b, "Bob H.");
        bob.deleteIdentity(work);
        assertEquals(List.of("Bob H."), bob.identities().stream().map(Identity::name).toList());
        assertEquals(1, bob.messageIds(b).size(), "the other identity's mail stays");
        assertTrue(work.keys().stream().allMatch(k -> k.seed() == null || isZero(k.seed())), "keys erased");

        // as saved
        MailClient again = net.reopen(tmp.resolve("bob"), 1);
        assertEquals(List.of("Bob H."), again.identities().stream().map(Identity::name).toList());
        assertEquals(1, again.messages(again.identities().get(0)).size());
        String owner = work.ah().toHex().substring(0, 16);
        try (java.util.stream.Stream<Path> files = java.nio.file.Files.walk(tmp.resolve("bob"))) {
            assertTrue(files.noneMatch(f -> f.getFileName().toString().startsWith(owner)),
                    "no file of the deleted identity is left");
        }
        assertThrows(IllegalArgumentException.class, () -> bob.renameIdentity(work, "x"));
    }

    private static boolean isZero(byte[] b) {
        for (byte x : b) {
            if (x != 0) {
                return false;
            }
        }
        return true;
    }

    @Test
    void publicMailWithoutEnoughWorkIsIgnored() throws Exception {
        MailNet net = new MailNet(NetworkConditions.PERFECT, 23, 8, MailConfig.DEFAULT.withPow(8, 0));
        MailClient bob = net.client(tmp.resolve("bob"), 1);
        Identity b = bob.createIdentity("Bob");
        net.await(bob.publishBundle(b));
        KeyBundle bundle = b.bundle(MailNet.R);
        Bytes32 mbx = Mailboxes.pub(b.ah(), Protocol.epoch(net.scheduler.now()));
        List<Fragment> fs = MessageCodec.encode(text("spam", "buy now"), Bytes32.random(MailNet.R), b.ah(), null, null,
                null, 0, MailNet.P, 16, MailNet.R);
        EmailPacket e = EmailPacket.seal(fs.get(0), bundle.kemPublicKey(), MailNet.P, MailNet.R)
                .withWork(Protocol.POW_FLOOR);
        net.await(net.nodes.get(4).store(e));
        net.await(net.nodes.get(4).store(IndexPacket.forStore(mbx, e.key(), e.dv(), ProofOfWork.compute(mbx,
                e.key(), 3))));
        assertEquals(0, net.await(bob.poll(b)).size(), "3 bits of work where the bundle asks for 8");
        net.await(net.nodes.get(4).store(IndexPacket.forStore(Mailboxes.pub(b.ah(),
                Protocol.epoch(net.scheduler.now())), e.key(), e.dv(), ProofOfWork.NONE)));
        assertEquals(0, net.await(bob.poll(b)).size());
    }

    @Test
    void mailGoesThroughRelaysAndDeletionsWaitForDeliveryToShow() throws Exception {
        // M7: storing, reading and deleting through relays; the reader deletes
        // up to six hours later; the sender sees the delivery then
        MailNet net = new MailNet(NetworkConditions.PERFECT, 23, 20, MailConfig.DEFAULT);
        net.enableRelays();
        MailClient alice = net.relayedClient(tmp.resolve("alice"), 0);
        MailClient bob = net.relayedClient(tmp.resolve("bob"), 1);
        bob.setDeletionDelay(java.time.Duration.ofHours(6));
        Identity a = alice.createIdentity("Alice");
        Identity b = bob.createIdentity("Bob");
        net.await(alice.publishBundle(a));
        net.await(bob.publishBundle(b));
        net.run(60_000); // a store through relays is done when the last relay has waited and stored

        MailClient.SendResult r = net.await(alice.send(a, b.address(), text("relayed", "through relays"), true));
        assertEquals(r.fragments(), r.keys().size());
        net.run(60_000); // the relays' delays
        List<ReceivedMessage> got = net.await(bob.poll(b));
        assertEquals(1, got.size());
        assertTrue(got.get(0).text().endsWith("through relays"));
        assertEquals(a.address(), got.get(0).signer());
        assertFalse(net.await(alice.delivered(r.keys(), r.dvs())), "Bob has not deleted it yet");
        assertTrue(net.await(bob.poll(b)).isEmpty(), "read once, though still in the DHT");
        net.run(7 * HOUR);
        assertTrue(net.await(alice.delivered(r.keys(), r.dvs())), "deleted within six hours: delivered");
    }

    @Test
    void deletionsThatWaitRemoveTheMailItselfAndAreRepeatedWhenNobodyAnswers() throws Exception {
        MailNet net = new MailNet(NetworkConditions.PERFECT, 24, 20, MailConfig.DEFAULT);
        MailClient alice = net.client(tmp.resolve("alice"), 0);
        MailClient bob = net.client(tmp.resolve("bob"), 1);
        bob.setDeletionDelay(java.time.Duration.ofHours(6));
        Identity a = alice.createIdentity("Alice");
        Identity b = bob.createIdentity("Bob");
        net.await(alice.publishBundle(a));
        net.await(bob.publishBundle(b));
        MailClient.SendResult r = net.await(alice.send(a, b.address(), text("x", "y"), true));
        assertEquals(1, net.await(bob.poll(b)).size());
        assertTrue(holders(net, r) > 0);

        // Bob's node is cut off when the time comes: nothing is deleted elsewhere
        net.transports.get(1).setOnline(false);
        net.run(7 * HOUR);
        assertTrue(holders(net, r) > 0);
        net.transports.get(1).setOnline(true);
        net.run(HOUR);
        net.await(bob.poll(b));
        net.run(60_000);
        assertEquals(0, holders(net, r), "the Email packets are gone, not only the Index entries");
    }

    @Test
    void mailIsNotReplacedByAnotherWithItsMessageId() throws Exception {
        // the Message-ID is the MSID, and a reply passes it on in References
        MailNet net = new MailNet(NetworkConditions.PERFECT, 25, 12, MailConfig.DEFAULT);
        MailClient alice = net.client(tmp.resolve("alice"), 0);
        MailClient bob = net.client(tmp.resolve("bob"), 1);
        Identity a = alice.createIdentity("Alice");
        Identity b = bob.createIdentity("Bob");
        net.await(alice.publishBundle(a));
        net.await(bob.publishBundle(b));
        MailClient.SendResult r = net.await(alice.send(a, b.address(), text("real", "the real text"), true));
        assertEquals(1, net.await(bob.poll(b)).size());

        i2p.tegami.protocol.Bytes32 ah = i2p.tegami.protocol.Bytes32.of(b.address().hash());
        i2p.tegami.protocol.data.KeyBundle bundle = net.await(net.nodes.get(5)
                .retrieveBundle(i2p.tegami.protocol.data.KeyBundle.bkey(b.address().hash()))).orElseThrow();
        i2p.tegami.protocol.data.Fragment f = MessageCodec.encode(text("fake", "another text"), r.msid(), ah, null, null,
                null, 0, MailNet.P, 16, MailNet.R).get(0);
        i2p.tegami.protocol.data.EmailPacket e = i2p.tegami.protocol.data.EmailPacket.seal(f, bundle.kemPublicKey(),
                MailNet.P, MailNet.R).withWork(Protocol.POW_FLOOR);
        i2p.tegami.protocol.Bytes32 mbx = i2p.tegami.protocol.Mailboxes.pub(ah,
                i2p.tegami.protocol.Protocol.epoch(net.scheduler.now()));
        net.await(net.nodes.get(5).store(e));
        net.await(net.nodes.get(5).store(i2p.tegami.protocol.data.IndexPacket.forStore(mbx, e.key(), e.dv(),
                i2p.tegami.protocol.ProofOfWork.compute(mbx, e.key(), bundle.pow()))));
        assertTrue(net.await(bob.poll(b)).isEmpty(), "taken from the DHT, but not delivered");
        assertEquals(1, bob.messageIds(b).size());
        assertTrue(bob.messages(b).get(0).text().contains("the real text"));
    }

    private static long holders(MailNet net, MailClient.SendResult r) {
        return net.stores.stream().filter(n -> r.keys().stream().anyMatch(k -> n.emailMeta(k) != null)).count();
    }

    /** A mailbox that could not be read says nothing about the others, and is read again. */
    @Test
    void oneMailboxThatCannotBeReadDoesNotHideTheOthers() throws Exception {
        MailNet net = new MailNet(NetworkConditions.PERFECT, 5, 6, MailConfig.DEFAULT);
        MailClient alice = net.client(tmp.resolve("alice"), 0);
        int[] asked = new int[1];
        int[] fail = {0, 0}; // the first and the last call to retrieveIndex that fail
        i2p.tegami.dht.MailNetwork flaky = (i2p.tegami.dht.MailNetwork) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {i2p.tegami.dht.MailNetwork.class}, (p, method, args) -> {
                    if (method.getName().equals("retrieveIndex")) {
                        asked[0]++;
                        if (asked[0] >= fail[0] && asked[0] <= fail[1]) {
                            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("lost"));
                        }
                    }
                    return method.invoke(net.nodes.get(1), args);
                });
        MailClient bob = new MailClient(flaky, net.scheduler, i2p.tegami.core.LocalStore.create(tmp.resolve("bob"),
                MailNet.PASSWORD, LocalStoreTest.cheap(), MailNet.R), net.config, MailNet.P, MailNet.R);
        Identity b = bob.createIdentity("Bob");
        net.await(bob.publishBundle(b));
        net.await(alice.send(null, b.address(), text("hello", "body"), false));

        fail[0] = 2; // today's comes first, and the mail is there
        fail[1] = 2;
        assertInstanceOf(IllegalStateException.class, net.failure(bob.poll(b)), "says that it was not complete");
        assertTrue(asked[0] > 2, "went on");
        assertEquals(1, bob.messageIds(b).size(), "the mail in the other mailbox was read");
        int all = asked[0];
        asked[0] = 0;
        fail[1] = 0;
        assertTrue(net.await(bob.poll(b)).isEmpty());
        assertEquals(all, asked[0], "the mailbox that failed was read again");

        // no network at all: it does not wait for every mailbox
        asked[0] = 0;
        fail[0] = 1;
        fail[1] = 100;
        assertInstanceOf(IllegalStateException.class, net.failure(bob.poll(b)));
        assertEquals(Math.min(3, all), asked[0]);
    }

    /** A network that counts the reads of mailboxes, and can keep the end of a store to itself. */
    private static i2p.tegami.dht.MailNetwork watched(i2p.tegami.dht.MailNetwork to, int[] reads, boolean[] silent) {
        return (i2p.tegami.dht.MailNetwork) java.lang.reflect.Proxy.newProxyInstance(GateATest.class.getClassLoader(),
                new Class<?>[] {i2p.tegami.dht.MailNetwork.class}, (p, method, args) -> {
                    if (method.getName().equals("retrieveIndex")) {
                        reads[0]++;
                    }
                    Object r = method.invoke(to, args);
                    return silent[0] && method.getName().equals("store")
                            ? new java.util.concurrent.CompletableFuture<Object>() : r;
                });
    }

    @Test
    void aQuickPollReadsTheOtherDaysOnlyOnceAnHour() throws Exception {
        MailNet net = new MailNet(NetworkConditions.PERFECT, 7, 5, MailConfig.DEFAULT);
        int[] reads = new int[1];
        MailClient bob = new MailClient(watched(net.nodes.get(1), reads, new boolean[1]), net.scheduler,
                LocalStore.create(tmp.resolve("bob"), MailNet.PASSWORD, LocalStoreTest.cheap(), MailNet.R), net.config,
                MailNet.P, MailNet.R);
        Identity b = bob.createIdentity("Bob");
        long day = 86_400_000L;
        net.scheduler.advance(day - net.scheduler.now() % day + day / 2); // noon
        int[] expected = {4, 1, 1, 3}; // the first: the day the identity was made, too, and perhaps the one before
        long[] wait = {120_000, 120_000, 3_600_000, 0};
        for (int i = 0; i < expected.length; i++) {
            reads[0] = 0;
            net.await(bob.poll(b, true));
            assertTrue(reads[0] == expected[i] || i == 0 && reads[0] == 5, "poll " + i + ": " + reads[0]);
            net.scheduler.advance(wait[i]);
        }
        reads[0] = 0;
        net.await(bob.poll(b));
        assertEquals(3, reads[0], "asked for by the user");
        net.scheduler.advance(day / 2 - 6_000_000); // about 20 minutes before midnight
        net.await(bob.poll(b, true));
        reads[0] = 0;
        net.await(bob.poll(b, true));
        assertEquals(3, reads[0], "clocks differ: near midnight every time");
    }

    /** One key in the mailboxes of two addresses: the requests must not show that one client reads both. */
    @Test
    void whatOneIdentityLookedForDoesNotShowForAnother() throws Exception {
        MailNet net = new MailNet(NetworkConditions.PERFECT, 8, 8, MailConfig.DEFAULT);
        MailNetwork real = net.nodes.get(0);
        Bytes32 key = Bytes32.random(MailNet.R);
        int[] asked = {0};
        MailNetwork watched = (MailNetwork) java.lang.reflect.Proxy.newProxyInstance(MailNetwork.class.getClassLoader(),
                new Class<?>[] {MailNetwork.class}, (p, m, args) -> {
                    if (m.getName().equals("retrieveEmailAt") && key.equals(args[0])) {
                        asked[0]++;
                    }
                    return m.invoke(real, args);
                });
        MailClient bob = net.client(tmp.resolve("bob"), watched);
        Identity[] ids = {bob.createIdentity("Bob"), bob.createIdentity("Robert")};
        for (Identity id : ids) {
            net.await(bob.publishBundle(id));
            Bytes32 mbx = Mailboxes.pub(id.ah(), Protocol.epoch(net.scheduler.now()));
            net.await(net.nodes.get(4).store(IndexPacket.forStore(mbx, key, Bytes32.random(MailNet.R),
                    ProofOfWork.compute(mbx, key, id.pow()))));
        }
        for (int round = 1; round <= 3; round++) {
            net.await(java.util.concurrent.CompletableFuture.allOf(bob.poll(ids[0]), bob.poll(ids[1])));
            // as often as two clients would: at the first two checks, and then not for a while
            assertEquals(2 * Math.min(round, 2), asked[0], "after round " + round);
        }
    }

    /** Whether the packet arrived takes long to find out; the recipient need not wait for that. */
    @Test
    void theIndexEntryFollowsAtOnce() throws Exception {
        MailNet net = new MailNet(NetworkConditions.PERFECT, 8, 8, MailConfig.DEFAULT);
        MailClient bob = net.client(tmp.resolve("bob"), 0);
        Identity b = bob.createIdentity("Bob");
        net.await(bob.publishBundle(b));
        // mail goes out as ever, but whether it arrived is never known
        MailNetwork real = net.nodes.get(1);
        MailNetwork silent = (MailNetwork) java.lang.reflect.Proxy.newProxyInstance(MailNetwork.class.getClassLoader(),
                new Class<?>[] {MailNetwork.class}, (p, m, args) -> {
                    if (m.getName().equals("store") && args.length == 2 && args[0] instanceof EmailPacket e) {
                        real.store(e).thenRun((Runnable) args[1]);
                        return new java.util.concurrent.CompletableFuture<>();
                    }
                    return m.invoke(real, args);
                });
        MailClient alice = net.client(tmp.resolve("alice"), silent);
        java.util.concurrent.CompletableFuture<MailClient.SendResult> sending =
                alice.send(null, b.address(), text("hello", "body"), false);
        net.scheduler.advance(60_000);
        assertFalse(sending.isDone());
        net.await(bob.poll(b));
        assertEquals(1, bob.messageIds(b).size());
    }

    /** A mail with more entries than a poll reads of strangers' junk: read at once, and without its own entries in the way. */
    @Test
    void aLongMailIsReadToItsEnd() throws Exception {
        MailConfig d = MailConfig.DEFAULT;
        MailConfig one = new MailConfig(d.kemLifetime(), d.rotateBefore(), d.pairValid(), d.bundleRepublish(),
                d.bundleMaxAge(), 0, 0, d.storeAttempts(), d.retryDelay(), d.retention(), 1);
        MailNet net = new MailNet(NetworkConditions.PERFECT, 8, 8, one);
        MailClient alice = net.client(tmp.resolve("alice"), 0);
        int[] pages = {0};
        int[] lose = {0};
        MailClient bob = net.client(tmp.resolve("bob"), new HostileNodesTest.Net(net.nodes.get(1)) {
            @Override
            public java.util.concurrent.CompletableFuture<i2p.tegami.dht.DhtNode.IndexPage> retrieveIndex(Bytes32 mbx,
                    int minPow, i2p.tegami.protocol.data.IndexCursor after) {
                pages[0]++;
                return super.retrieveIndex(mbx, minPow, after);
            }

            @Override
            public java.util.concurrent.CompletableFuture<i2p.tegami.dht.DhtNode.Located<EmailPacket>> retrieveEmailAt(
                    Bytes32 key) {
                if (lose[0] > 0 && lose[0]-- == 1) {
                    return java.util.concurrent.CompletableFuture.failedFuture(new java.io.IOException("the time was up"));
                }
                return super.retrieveEmailAt(key);
            }
        });
        bob.setDeletionDelay(Duration.ofHours(6));
        Identity a = alice.createIdentity("Alice");
        Identity b = bob.createIdentity("Bob");
        net.await(alice.publishBundle(a));
        net.await(bob.publishBundle(b));
        net.await(bob.send(b, a.address(), text("hello", "x"), true));
        assertEquals(1, net.await(alice.poll(a)).size());

        net.await(alice.send(a, b.address(), withAttachment("Alice", MessageCodecTest.random(1_600_000)), true));
        // the first poll breaks off after a page and a half, as on a phone
        lose[0] = 150;
        assertNotNull(net.failure(bob.poll(b, true)));
        assertEquals(0, bob.messages(b).size());
        lose[0] = 0;
        assertEquals(1, net.await(bob.poll(b, true)).size(), "what was read before does not hide the rest");

        net.await(bob.poll(b, true));
        pages[0] = 0;
        net.await(bob.poll(b, true));
        assertEquals(2, pages[0], "a page of each mailbox, though the entries are still there");
    }
}
