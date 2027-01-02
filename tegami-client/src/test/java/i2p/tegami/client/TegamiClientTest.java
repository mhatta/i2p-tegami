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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.client.ClientException.Reason;
import i2p.tegami.core.MailConfig;
import i2p.tegami.core.ReceivedMessage;
import i2p.tegami.crypto.Address;
import i2p.tegami.core.LocalStore;
import i2p.tegami.crypto.store.KdfParameters;
import i2p.tegami.crypto.store.MasterKey;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.transport.Scheduler;
import i2p.tegami.transport.VirtualScheduler;
import i2p.tegami.transport.i2cp.I2cpConfig;
import i2p.tegami.transport.sim.NetworkConditions;
import i2p.tegami.transport.sim.SimNetwork;

/**
 * The client called directly, as the Android app does: no HTTP, no polling of
 * its own. What the plugin's API adds is tested with the plugin (EngineTest).
 */
class TegamiClientTest {
    static final SecureRandom R = new SecureRandom();
    final VirtualScheduler s = new VirtualScheduler(1_797_400_000_000L);
    final SimNetwork net = new SimNetwork(s, NetworkConditions.I2P_LIKE, 11);
    @TempDir
    Path tmp;
    TegamiClient a;
    TegamiClient b;

    static KdfParameters cheap() {
        byte[] salt = new byte[KdfParameters.SALT_SIZE];
        R.nextBytes(salt);
        return new KdfParameters(8, 1, 1, salt);
    }

    TegamiClient client(String name) {
        return client(name, ClientConfig.AutoLock.SCREEN);
    }

    TegamiClient client(String name, ClientConfig.AutoLock lock) {
        return new TegamiClient(new ClientConfig(tmp.resolve(name), tmp.resolve("nodes.txt"), 0, null,
                lock, TegamiClientTest::cheap, ProtocolParams.DEFAULT, MailConfig.DEFAULT), s);
    }

    static byte[] utf8(String t) {
        return t.getBytes(StandardCharsets.UTF_8);
    }

    static ClientException refused(Reason reason, Executable e) {
        ClientException x = assertThrows(ClientException.class, e);
        assertEquals(reason, x.reason(), x.getMessage());
        return x;
    }

    @AfterEach
    void close() {
        for (TegamiClient c : new TegamiClient[] {a, b}) {
            if (c != null) {
                c.close();
            }
        }
    }

    @Test
    void twoClientsWriteToEachOther() throws Exception {
        a = client("a");
        a.startNode(net.addNode());
        Files.copy(tmp.resolve("a/node/destination.txt"), tmp.resolve("nodes.txt"));
        b = client("b");
        assertEquals(Status.NodeState.STARTING, b.status().node());
        b.startNode(net.addNode());
        assertEquals(Status.NodeState.RUNNING, b.status().node());
        assertTrue(s.runUntil(() -> a.status().peers() > 0 && b.status().peers() > 0, 600_000));
        a.setup(utf8("correct horse"));
        b.setup(utf8("battery staple"));
        a.setAutoLockMinutes(0);
        assertTrue(a.status().ready());
        String alice = a.createIdentity("Alice").address().toString();
        String bob = b.createIdentity("Bob").address().toString();
        assertTrue(s.runUntil(() -> a.identity(alice).published() > 0 && b.identity(bob).published() > 0, 3_600_000));

        String id = a.send(alice, bob + "@tegami", "手紙", "こんにちは",
                List.of(new Mime.Attachment("x.bin", null, new byte[] {1, 2, 3})), true);
        assertEquals(SentMail.State.SENDING, a.sent(id).state());
        assertNull(a.sent(id).recipients().get(0).fragments());
        refused(Reason.BUSY, () -> a.retry(id));
        refused(Reason.BUSY, () -> a.deleteIdentity(alice, utf8("correct horse")));
        assertTrue(s.runUntil(() -> state(a, id) == SentMail.State.SENT, 3_600_000), () -> error(a, id));
        assertTrue(a.sent(id).kept());
        assertEquals("手紙", Mime.parse(a.sentContent(id)).subject());
        a.setKeepSentContent(false, true);
        assertFalse(a.sent(id).kept());
        assertNull(a.sentContent(id));
        refused(Reason.CONTENT_NOT_KEPT, () -> a.retry(id));

        // polls only when told to, and says when it is done: what a background job needs
        s.advance(3 * 3_600_000);
        assertEquals(0, b.unseen(), "no polling of its own");
        // after half an hour the screen is locked, but mail still comes
        assertTrue(b.status().screenLocked());
        assertFalse(b.status().unlocked());
        CompletableFuture<Void> check = b.check();
        assertTrue(b.checking());
        assertTrue(s.runUntil(check::isDone, 3_600_000));
        assertFalse(check.isCompletedExceptionally());
        fetch(s, b);
        assertEquals(1, b.unseen());
        refused(Reason.LOCKED, () -> b.messages(bob));
        b.unlock(utf8("battery staple"));
        MessageSummary m = b.messages(bob).get(0);
        assertEquals(1, b.unseen(bob));
        assertTrue(b.lastCheck(bob) > 0 && b.lastCheck(bob) <= s.now());
        String other = b.createIdentity("Bob at work").address().toString();
        assertEquals(0, b.unseen(other));
        assertEquals(0, b.lastCheck(other), "not looked there yet");
        b.deleteIdentity(other, utf8("battery staple"));
        refused(Reason.NO_SUCH_IDENTITY, () -> b.unseen(other));
        assertEquals(alice, m.signer());
        assertEquals("手紙", m.subject());
        assertEquals(1, m.attachments());
        assertFalse(m.seen());
        b.setSeen(bob, m.id(), true);
        assertTrue(b.messages(bob).get(0).seen());
        assertEquals(0, b.unseen());
        ReceivedMessage r = b.message(bob, m.id());
        assertEquals("こんにちは", Mime.parse(r.message()).text());
        assertArrayEquals(new byte[] {1, 2, 3}, Mime.attachment(r.message(), 0));
        b.deleteMessage(bob, m.id());
        assertTrue(b.messages(bob).isEmpty());
        refused(Reason.NO_SUCH_MESSAGE, () -> b.message(bob, m.id()));
    }

    /** Delivers what {@code from} was told to send, and fetches it, also behind a locked screen. */
    private void deliver(TegamiClient from, TegamiClient to) throws Exception {
        assertTrue(s.runUntil(() -> !from.sending(), 7_200_000));
        fetch(s, to);
    }

    /**
     * Looks for new mail several times: datagrams get lost, and with so few
     * nodes there is nobody else to ask. What was not found is looked for again
     * at the next checks, at growing intervals.
     */
    static void fetch(VirtualScheduler s, TegamiClient c) {
        for (int i = 0; i < 5; i++) {
            CompletableFuture<Void> check = c.check();
            assertTrue(s.runUntil(check::isDone, 7_200_000));
            s.advance(i * 600_000L);
        }
    }

    @Test
    void draftsAreKeptUntilTheyAreDone() throws Exception {
        a = client("a");
        refused(Reason.LOCKED, () -> a.drafts());
        a.setup(utf8("correct horse"));
        a.setAutoLockMinutes(0);
        String alice = a.createIdentity("Alice").address().toString();
        assertEquals(List.of(), a.drafts());
        Draft first = a.saveDraft(new Draft(null, 0, alice, true, "tg1not finished", "", "", "手紙", "こん", null));
        s.advance(1000);
        Draft second = a.saveDraft(new Draft(null, 0, null, false, "", "", "", "", "x",
                new TegamiClient.Answered(alice, "00")));
        assertEquals(List.of(second, first), a.drafts(), "the last saved first");
        s.advance(1000);
        Draft again = a.saveDraft(new Draft(first.id(), 0, alice, true, "", "", "", "手紙", "こんにちは", null));
        assertEquals(first.id(), again.id());
        a.lock();
        a.unlock(utf8("correct horse"));
        assertEquals(List.of(again, second), a.drafts());
        a.deleteDraft(second.id());
        a.deleteDraft(second.id());
        assertEquals(List.of(again), a.drafts());
        refused(Reason.BAD_ID, () -> a.deleteDraft("../state"));
        refused(Reason.BAD_ID, () -> a.saveDraft(new Draft("x", 0, null, false, "", "", "", "", "", null)));
        assertThrows(IllegalArgumentException.class, () -> a.setDocument("drafts", 1L));
    }

    @Test
    void theTrashKeepsMailUntilItIsEmptied() throws Exception {
        a = client("a");
        a.startNode(net.addNode());
        Files.copy(tmp.resolve("a/node/destination.txt"), tmp.resolve("nodes.txt"));
        b = client("b");
        b.startNode(net.addNode());
        assertTrue(s.runUntil(() -> a.status().peers() > 0 && b.status().peers() > 0, 600_000));
        a.setup(utf8("correct horse"));
        b.setup(utf8("battery staple"));
        a.setAutoLockMinutes(0);
        b.setAutoLockMinutes(0);
        String bob = b.createIdentity("Bob").address().toString();
        assertTrue(s.runUntil(() -> b.identity(bob).published() > 0, 3_600_000));
        for (String subject : List.of("one", "two", "three")) {
            a.send(null, bob, subject, "x", List.of(), false);
        }
        deliver(a, b);
        assertEquals(3, b.unseen());
        java.util.Map<String, String> ids = new java.util.HashMap<>();
        b.messages(bob).forEach(m -> ids.put(m.subject(), m.id()));

        b.setPlace(bob, ids.get("one"), MessageSummary.Place.TRASH);
        b.setPlace(bob, ids.get("two"), MessageSummary.Place.MARKED);
        assertEquals(List.of("three"), b.messages(bob).stream().map(MessageSummary::subject).toList());
        assertEquals(List.of("three"), b.search(bob, "x").stream().map(MessageSummary::subject).toList());
        assertEquals(2, b.trash(bob).size());
        assertEquals(1, b.unseen());
        b.lock();
        b.unlock(utf8("battery staple"));
        assertEquals(MessageSummary.Place.TRASH, b.place(bob, ids.get("one")));
        assertEquals(MessageSummary.Place.MARKED, b.place(bob, ids.get("two")));
        assertEquals(MessageSummary.Place.INBOX, b.place(bob, ids.get("three")));
        b.setPlace(bob, ids.get("two"), MessageSummary.Place.INBOX);
        assertEquals(2, b.messages(bob).size());

        b.emptyTrash(bob);
        assertEquals(List.of(), b.trash(bob));
        assertEquals(2, b.messages(bob).size());
        assertEquals(null, b.place(bob, ids.get("one")));
        refused(Reason.NO_SUCH_MESSAGE, () -> b.setPlace(bob, ids.get("one"), MessageSummary.Place.INBOX));

        // until 0.4.0 the trash was in the engine's document for mail programs
        b.setDocument("imap_" + bob, java.util.Map.of("trash", List.of(ids.get("two")), "hidden", List.of()));
        b.lock();
        MasterKey mk = MasterKey.derive(utf8("battery staple"),
                KdfParameters.decode(Files.readAllBytes(tmp.resolve("b/mail/derivparams"))));
        try (LocalStore store = LocalStore.withKey(tmp.resolve("b/mail"), mk, new SecureRandom())) {
            store.delete("trash");
        }
        b.unlock(utf8("battery staple"));
        assertEquals(List.of("two"), b.trash(bob).stream().map(MessageSummary::subject).toList());
    }

    @Test
    void mailIsFoundByAllOfItsWords() throws Exception {
        a = client("a");
        a.startNode(net.addNode());
        Files.copy(tmp.resolve("a/node/destination.txt"), tmp.resolve("nodes.txt"));
        b = client("b");
        b.startNode(net.addNode());
        assertTrue(s.runUntil(() -> a.status().peers() > 0 && b.status().peers() > 0, 600_000));
        a.setup(utf8("correct horse"));
        b.setup(utf8("battery staple"));
        a.setAutoLockMinutes(0);
        b.setAutoLockMinutes(0);
        String alice = a.createIdentity("Alice").address().toString();
        String bob = b.createIdentity("Bob").address().toString();
        assertTrue(s.runUntil(() -> a.identity(alice).published() > 0 && b.identity(bob).published() > 0, 3_600_000));
        a.send(alice, bob, "来週の予定", "図書館で会いましょう。Ｃａｆｅ も近くにあります。",
                List.of(new Mime.Attachment("地図.pdf", null, new byte[] {1})), true);
        a.send(null, bob, "Nobody", "library", List.of(), false);
        deliver(a, b);
        assertEquals(2, b.messages(bob).size());

        for (String words : List.of("予定", "図書館", "CAFE 予定", "cafe　会い", "地図", alice.substring(0, 20), "alice 図書")) {
            assertEquals(List.of("来週の予定"), b.search(bob, words).stream().map(MessageSummary::subject).toList(), words);
        }
        assertEquals(List.of(), b.search(bob, "図書館 nobody"), "all of the words");
        assertEquals(List.of(), b.search(bob, "tg1"), "which every address has");
        assertEquals(2, b.search(bob, " ").size());
        assertEquals(List.of(), b.search(bob, "花子"));
        b.putContact("花子", alice);
        assertEquals(1, b.search(bob, "花子").size());
        refused(Reason.NO_SUCH_IDENTITY, () -> b.search(alice, "x"));

        assertEquals(2, a.searchSent(bob).size());
        assertEquals(1, a.searchSent("地図 会い").size());
        a.setKeepSentContent(false, true);
        assertEquals(0, a.searchSent("会い").size(), "the text was not kept");
        assertEquals(1, a.searchSent("来週").size());
    }

    @Test
    void whomNotToTakeMailFrom() throws Exception {
        a = client("a");
        a.startNode(net.addNode());
        Files.copy(tmp.resolve("a/node/destination.txt"), tmp.resolve("nodes.txt"));
        b = client("b");
        b.startNode(net.addNode());
        assertTrue(s.runUntil(() -> a.status().peers() > 0 && b.status().peers() > 0, 600_000));
        a.setup(utf8("correct horse"));
        b.setup(utf8("battery staple"));
        a.setAutoLockMinutes(0);
        b.setAutoLockMinutes(0);
        String alice = a.createIdentity("Alice").address().toString();
        String bob = b.createIdentity("Bob").address().toString();
        String open = b.createIdentity("Open").address().toString();
        assertTrue(s.runUntil(() -> a.identity(alice).published() > 0 && b.identity(bob).published() > 0
                && b.identity(open).published() > 0, 3_600_000));

        assertEquals(List.of(), b.blocked());
        assertTrue(b.takesAnonymous(bob));
        refused(Reason.BAD_ADDRESS, () -> b.setBlocked("tg1nonsense", true));
        refused(Reason.NO_SUCH_IDENTITY, () -> b.setTakesAnonymous(alice, false));
        b.setBlocked(alice + "@tegami", true);
        b.setBlocked(alice, true);
        assertEquals(List.of(alice), b.blocked());
        b.setTakesAnonymous(bob, false);
        assertFalse(b.takesAnonymous(bob));
        assertTrue(b.takesAnonymous(open));

        // also after a restart of the store, and while the screen is locked
        b.lock();
        b.unlock(utf8("battery staple"));
        b.lockScreen();
        a.send(alice, bob, "signed", "x", List.of(), true);
        a.send(null, bob, "anonymous", "x", List.of(), false);
        a.send(null, open, "anonymous", "x", List.of(), false);
        deliver(a, b);
        assertEquals(1, b.unseen());
        b.unlock(utf8("battery staple"));
        assertEquals(List.of(), b.messages(bob));
        assertEquals(1, b.messages(open).size(), "the other address still takes it");

        b.setBlocked(alice, false);
        b.setTakesAnonymous(bob, true);
        a.send(alice, bob, "again", "x", List.of(), true);
        deliver(a, b);
        // datagrams get lost: what was sent while she was blocked may be complete only now, after this one
        assertTrue(b.messages(bob).stream().anyMatch(m -> m.subject().equals("again")));

        // more work
        refused(Reason.BAD_SETTING, () -> b.setWork(bob, 15));
        refused(Reason.BAD_SETTING, () -> b.setWork(bob, 21));
        b.setWork(bob, 18);
        assertEquals(18, b.identity(bob).pow());
        assertEquals(16, b.identity(open).pow());
        assertTrue(s.runUntil(() -> b.identity(bob).published() == s.now(), 3_600_000));

        b.setTakesAnonymous(bob, false);
        b.deleteIdentity(bob, utf8("battery staple"));
        assertEquals(1, b.identities().size());
    }

    @Test
    void savedMailIsThereWithoutTheRouter() throws Exception {
        a = client("a");
        a.setup(utf8("correct horse"));
        assertFalse(a.status().ready());
        String alice = a.createIdentity("Alice").address().toString();
        a.putContact("Alice", alice);
        a.startNode(net.addNode());
        Files.copy(tmp.resolve("a/node/destination.txt"), tmp.resolve("nodes.txt"));
        b = client("b");
        b.startNode(net.addNode());
        assertTrue(a.status().ready());
        a.setAutoLockMinutes(0);
        assertTrue(s.runUntil(() -> a.identity(alice).published() > 0, 3_600_000),
                "an identity made before the node ran is published once it has peers");
        a.send(alice, alice, "to myself", "x", List.of(), true);
        assertTrue(s.runUntil(() -> state(a, only(a)) == SentMail.State.SENT, 3_600_000), () -> error(a, only(a)));
        fetch(s, a);
        assertEquals(1, a.messages(alice).size());
        a.close();

        a = client("a"); // the router is off
        a.unlock(utf8("correct horse"));
        assertEquals(Status.NodeState.STARTING, a.status().node());
        assertFalse(a.status().ready());
        s.advance(2 * 3_600_000);
        MessageSummary m = a.messages(alice).get(0);
        assertEquals("to myself", m.subject());
        assertEquals("x", Mime.parse(a.message(alice, m.id()).message()).text());
        assertEquals(1, a.sent().size());
        assertEquals("Alice", a.contacts().get(0).name());
        refused(Reason.NOT_CONNECTED, () -> a.check());
        refused(Reason.NOT_CONNECTED, () -> a.retry(only(a)));
        assertEquals(SentMail.State.SENT, a.sent(only(a)).state(), "refused, not failed");
        a.deleteMessage(alice, m.id());
        assertTrue(a.messages(alice).isEmpty());
        a.startNode(net.addNode());
        assertTrue(a.status().ready(), "without opening the store again");
        assertTrue(s.runUntil(a.check()::isDone, 3_600_000));
    }

    @Test
    void aBundleIsNotPublishedToNobody() throws Exception {
        a = client("a");
        a.setup(utf8("correct horse"));
        a.setAutoLockMinutes(0);
        String alice = a.createIdentity("Alice").address().toString();
        a.startNode(net.addNode());
        s.advance(2 * 3_600_000);
        assertEquals(0, a.identity(alice).published(), "there is nobody else yet");
        Files.copy(tmp.resolve("a/node/destination.txt"), tmp.resolve("nodes.txt"));
        b = client("b");
        b.startNode(net.addNode());
        b.setup(utf8("battery staple"));
        assertTrue(s.runUntil(() -> a.identity(alice).published() > 0, 600_000));
        String id = b.send(null, alice, "found", "x", List.of(), false);
        assertTrue(s.runUntil(() -> state(b, id) != SentMail.State.SENDING, 3_600_000));
        assertEquals(SentMail.State.SENT, state(b, id), () -> error(b, id));
    }

    @Test
    void aRouterThatStopsIsNoticedAndMailGoesOnWhenItIsBack() throws Exception {
        a = client("a");
        a.startNode(net.addNode());
        Files.copy(tmp.resolve("a/node/destination.txt"), tmp.resolve("nodes.txt"));
        b = client("b");
        SimNetwork.SimTransport router = net.addNode();
        b.startNode(router);
        assertTrue(s.runUntil(() -> a.status().peers() > 0 && b.status().peers() > 0, 600_000));
        a.setup(utf8("correct horse"));
        b.setup(utf8("battery staple"));
        a.setAutoLockMinutes(0);
        b.setAutoLockMinutes(0);
        String bob = b.createIdentity("Bob").address().toString();
        assertTrue(s.runUntil(() -> b.identity(bob).published() > 0, 3_600_000));

        router.setRouter(false);
        assertEquals(Status.NodeState.FAILED, b.status().node());
        assertTrue(b.status().nodeError() != null);
        assertFalse(b.status().ready());
        refused(Reason.NOT_CONNECTED, b::check);
        refused(Reason.NOT_CONNECTED, () -> b.send(null, bob, "x", "x", List.of(), false));
        String id = a.send(null, bob, "while you were away", "x", List.of(), false);
        assertTrue(s.runUntil(() -> state(a, id) != SentMail.State.SENDING, 3_600_000));
        assertEquals(SentMail.State.SENT, state(a, id), () -> error(a, id));
        s.advance(3_600_000);
        assertEquals(0, b.unseen());

        router.setRouter(true);
        assertEquals(Status.NodeState.RUNNING, b.status().node());
        assertNull(b.status().nodeError());
        // it looks for mail by itself
        assertTrue(s.runUntil(() -> b.status().checking(), 60_000));
        fetch(s, b);
        assertEquals(1, b.unseen());
    }

    @Test
    void aRouterThatWasOffIsTriedAgainOnRequest() throws Exception {
        a = client("a");
        int port;
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = s.getLocalPort();
        }
        a.connect(new I2cpConfig("127.0.0.1", port, Map.of()));
        for (int i = 0; a.status().node() != Status.NodeState.FAILED; i++) {
            assertTrue(i < 600, "fails within a minute");
            Thread.sleep(100);
        }
        assertTrue(a.status().nodeError() != null);
        try (ServerSocket router = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
            router.setSoTimeout(20_000); // less than the minute between attempts
            a.connectNow();
            assertEquals(Status.NodeState.STARTING, a.status().node());
            router.accept().close();
        }
    }

    private static String only(TegamiClient c) {
        try {
            return c.sent().get(0).id();
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    private static SentMail.State state(TegamiClient c, String id) {
        try {
            return c.sent(id).state();
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    private static String error(TegamiClient c, String id) {
        try {
            return c.sent(id).error();
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void whatTheUserCanDoSomethingAboutHasAReason() throws Exception {
        a = client("a");
        refused(Reason.LOCKED, () -> a.contacts());
        refused(Reason.NOT_SET_UP, () -> a.unlock(utf8("correct horse")));
        refused(Reason.PASSWORD_TOO_SHORT, () -> a.setup(utf8("short")));
        a.setup(utf8("correct horse"));
        refused(Reason.ALREADY_SET_UP, () -> a.setup(utf8("correct horse")));
        String alice = a.createIdentity("Alice").address().toString();
        refused(Reason.NOT_CONNECTED, () -> a.check());
        refused(Reason.NOT_CONNECTED, () -> a.send(alice, alice, "", "", List.of(), true));
        a.startNode(net.addNode());
        refused(Reason.NO_SUCH_IDENTITY, () -> a.messages("tg1nobody"));
        refused(Reason.BAD_ID, () -> a.message(alice, "x"));
        refused(Reason.BAD_ID, () -> a.sent("../state"));
        refused(Reason.NO_SUCH_MESSAGE, () -> a.sent("0".repeat(32)));
        refused(Reason.BAD_ADDRESS, () -> a.send(alice, "nonsense", "", "", List.of(), true));
        refused(Reason.BAD_ADDRESS, () -> a.putContact("x", "nonsense"));
        refused(Reason.BAD_SETTING, () -> a.setAutoLockMinutes(2));
        byte[] h = new byte[32];
        R.nextBytes(h);
        String nobody = Address.fromHash(h).toString();
        refused(Reason.ANONYMOUS_SIGNED, () -> a.send(null, nobody, "", "", List.of(), true));
        byte[] big = new byte[300_000];
        R.nextBytes(big);
        ClientException e = refused(Reason.TOO_LARGE_FIRST_MAIL,
                () -> a.send(alice, nobody, "", "", List.of(new Mime.Attachment("big", null, big)), true));
        assertTrue(e.detail() > 50 && e.detail() < 120, "about how many KiB fit: " + e.detail());
        assertTrue(a.sent().isEmpty());

        a.lock();
        for (int i = 0; i < 3; i++) {
            refused(Reason.WRONG_PASSWORD, () -> a.unlock(utf8("wrong horse")));
        }
        assertEquals(1, refused(Reason.TOO_MANY_ATTEMPTS, () -> a.unlock(utf8("correct horse"))).detail());
        s.advance(1000);
        a.unlock(utf8("correct horse"));
    }

    /** The log of the router lies on the disk in the clear (audit before 0.4.0). */
    @Test
    void theLogDoesNotSayToWhomAMailWas() throws Exception {
        StringBuilder log = new StringBuilder();
        java.util.logging.Handler h = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord r) {
                log.append(r.getMessage()).append('\n');
                for (Throwable t = r.getThrown(); t != null; t = t.getCause()) {
                    log.append(t).append('\n');
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        java.util.logging.Logger all = java.util.logging.Logger.getLogger("i2p.tegami");
        all.addHandler(h);
        try {
            a = client("a");
            a.startNode(net.addNode());
            Files.copy(tmp.resolve("a/node/destination.txt"), tmp.resolve("nodes.txt"));
            b = client("b");
            b.startNode(net.addNode());
            assertTrue(s.runUntil(() -> a.status().peers() > 0, 600_000));
            a.setup(utf8("correct horse"));
            String alice = a.createIdentity("Alice").address().toString();
            byte[] ah = new byte[32];
            R.nextBytes(ah);
            String nobody = Address.fromHash(ah).toString();
            String id = a.send(alice, nobody, "x", "x", List.of(), true);
            assertTrue(s.runUntil(() -> state(a, id) == SentMail.State.FAILED, 3_600_000));
            assertTrue(error(a, id).contains(nobody), "the user is told");
        } finally {
            all.removeHandler(h);
        }
        assertTrue(log.toString().contains("failed"), log.toString());
        assertFalse(log.toString().contains("tg1"), log.toString());
        assertFalse(log.toString().contains("Alice"), log.toString());
    }

    @Test
    void aKeyKeptElsewhereOpensTheStore() throws Exception {
        a = client("a");
        a.setup(utf8("correct horse"));
        a.putContact(" ", "tg1" + Address.fromHash(new byte[32]).toString().substring(3) + "@tegami");
        assertEquals(12, a.contacts().get(0).name().length(), "named after its address");
        byte[] key = a.masterKey();
        a.lock();
        refused(Reason.LOCKED, () -> a.masterKey());
        assertFalse(a.unlockWithKey(() -> null));
        byte[] given = key.clone();
        assertTrue(a.unlockWithKey(() -> given));
        assertArrayEquals(new byte[32], given, "wiped");
        assertEquals(1, a.contacts().size());
        a.close();
        assertFalse(a.unlockWithKey(key::clone), "not after closing");
    }

    @Test
    void aCheckThatCannotReadTheMailboxesSaysSo() throws Exception {
        a = client("a");
        a.startNode(net.addNode());
        a.setup(utf8("correct horse"));
        a.setAutoLockMinutes(0);
        String alice = a.createIdentity("Alice").address().toString();
        a.setRelays(RelayMode.ALWAYS); // and there are none
        assertFalse(a.status().checkIncomplete());
        a.check();
        assertTrue(s.runUntil(() -> !a.checking(), 3_600_000));
        assertTrue(a.status().checkIncomplete());
        assertEquals(0, a.lastCheck(alice));
        a.setRelays(RelayMode.AUTO);
        a.check();
        assertTrue(s.runUntil(() -> !a.checking(), 3_600_000));
        assertFalse(a.status().checkIncomplete());
        long then = a.lastCheck(alice);
        assertTrue(then > 0);
        // one that fails does not count
        a.setRelays(RelayMode.ALWAYS);
        a.check();
        assertTrue(s.runUntil(() -> !a.checking(), 3_600_000));
        assertEquals(then, a.lastCheck(alice));
    }

    /** The clock goes on while a phone sleeps, but no timer runs. */
    @Test
    void whoeverWakesTheDeviceFindsTheScreenLocked() throws Exception {
        long[] asleep = new long[1];
        Scheduler sleepy = new Scheduler() {
            @Override
            public long now() {
                return s.now() + asleep[0];
            }

            @Override
            public void execute(Runnable task) {
                s.execute(task);
            }

            @Override
            public Cancellable schedule(long delayMillis, Runnable task) {
                return s.schedule(delayMillis, task);
            }
        };
        a = new TegamiClient(new ClientConfig(tmp.resolve("a"), tmp.resolve("nodes.txt"), 0, null,
                ClientConfig.AutoLock.SCREEN, TegamiClientTest::cheap, ProtocolParams.DEFAULT, MailConfig.DEFAULT), sleepy);
        a.setup(utf8("correct horse"));
        asleep[0] = 29 * 60_000;
        assertTrue(a.status().unlocked());
        asleep[0] = 30 * 60_000;
        assertTrue(a.status().screenLocked(), "asked for what to show");
        a.unlock(utf8("correct horse"));
        asleep[0] = 60 * 60_000;
        a.touch();
        assertTrue(a.status().screenLocked(), "touched before anything was asked");
    }

    @Test
    void aLockedScreenShowsNothingUntilItIsUnlocked() throws Exception {
        a = client("a");
        a.setup(utf8("correct horse"));
        String alice = a.createIdentity("Alice").address().toString();
        byte[] key = a.masterKey();
        a.lockScreen();
        for (Executable e : new Executable[] {() -> a.identities(), () -> a.messages(alice), () -> a.contacts(),
            () -> a.sent(), () -> a.settings(), () -> a.document("x"), () -> a.masterKey(),
            () -> a.createIdentity("B"), () -> a.setAutoLockMinutes(0)}) {
            refused(Reason.LOCKED, e);
        }
        refused(Reason.NOT_CONNECTED, () -> a.check());
        assertEquals(0, a.unseen());
        refused(Reason.WRONG_PASSWORD, () -> a.unlock(utf8("wrong horse")));
        assertFalse(a.unlockWithKey(() -> new byte[32]), "another key");
        assertTrue(a.status().screenLocked());
        assertTrue(a.unlockWithKey(key::clone));
        assertEquals(1, a.identities().size());
        a.lockScreen();
        a.unlock(utf8("correct horse"));
        assertTrue(a.status().unlocked());

        a.lock();
        a.lockScreen();
        assertFalse(a.status().screenLocked(), "nothing is open");
        refused(Reason.LOCKED, () -> a.unseen());
    }

    @Test
    void theReserveKeyIsKeptOnPaper() throws Exception {
        a = client("a");
        a.setup(utf8("correct horse"));
        a.setAutoLockMinutes(0);
        String alice = a.createIdentity("Alice").address().toString();
        assertFalse(a.reserveHint(), "not on the first day");
        s.advance(TegamiClient.RESERVE_HINT_AFTER_MS);
        assertTrue(a.reserveHint());
        refused(Reason.WRONG_PASSWORD, () -> a.reserveCopy(alice, utf8("something else")));
        String copy = a.reserveCopy(alice, utf8("correct horse")).toString();
        assertTrue(a.reserveHint(), "shown is not written down");
        refused(Reason.BAD_COPY, () -> a.checkReserveCopy(alice, copy.substring(1), false));
        a.checkReserveCopy(alice, copy, false);
        assertFalse(a.reserveHint());

        a.lockScreen();
        refused(Reason.LOCKED, () -> a.reserveCopy(alice, utf8("correct horse")));
        refused(Reason.LOCKED, () -> a.checkReserveCopy(alice, copy, true));
        a.unlock(utf8("correct horse"));
        assertTrue(a.identity(alice).hasReserveKey());
        a.checkReserveCopy(alice, copy, true);
        a.lock();
        a.unlock(utf8("correct horse"));
        assertFalse(a.identity(alice).hasReserveKey(), "erased from the store too");
        assertEquals(alice, a.identity(alice).address().toString());
        refused(Reason.NO_RESERVE_KEY, () -> a.reserveCopy(alice, utf8("correct horse")));

        a.createIdentity("Second");
        s.advance(TegamiClient.RESERVE_HINT_AFTER_MS);
        assertTrue(a.reserveHint());
        a.reserveHintSeen();
        assertFalse(a.reserveHint());
    }

    @Test
    void aStoreWithoutAPassword() throws Exception {
        a = client("a");
        refused(Reason.NOT_SET_UP, () -> a.unlockWithKey(() -> new byte[32]));
        assertFalse(a.status().initialized(), "opening makes no store");
        byte[] key = new byte[32];
        R.nextBytes(key);
        a.setupWithKey(key);
        assertTrue(a.status().initialized());
        assertFalse(a.status().password());
        refused(Reason.ALREADY_SET_UP, () -> a.setup(utf8("correct horse")));
        String alice = a.createIdentity("Alice").address().toString();
        a.lock();
        refused(Reason.NOT_SET_UP, () -> a.unlock(utf8("correct horse")));
        assertThrows(java.io.IOException.class, () -> a.unlockWithKey(() -> new byte[32]));
        assertTrue(a.unlockWithKey(key::clone));
        a.deleteIdentity(alice, null);
        assertTrue(a.identities().isEmpty());
    }

    @Test
    void thePasswordCanBeChangedAndMailGoesOn() throws Exception {
        a = client("a");
        a.startNode(net.addNode());
        Files.copy(tmp.resolve("a/node/destination.txt"), tmp.resolve("nodes.txt"));
        b = client("b");
        b.startNode(net.addNode());
        a.setup(utf8("correct horse"));
        b.setup(utf8("battery staple"));
        a.setAutoLockMinutes(0);
        b.setAutoLockMinutes(0);
        String alice = a.createIdentity("Alice").address().toString();
        String bob = b.createIdentity("Bob").address().toString();
        assertTrue(s.runUntil(() -> a.identity(alice).published() > 0 && b.identity(bob).published() > 0, 7_200_000));
        refused(Reason.PASSWORD_TOO_SHORT, () -> a.changePassword(utf8("correct horse"), utf8("short")));
        refused(Reason.WRONG_PASSWORD, () -> a.changePassword(utf8("wrong horse"), utf8("another horse")));
        a.lockScreen();
        refused(Reason.LOCKED, () -> a.changePassword(utf8("correct horse"), utf8("another horse")));
        a.unlock(utf8("correct horse"));

        // while a mail is on its way
        a.send(alice, bob, "hello", "text", List.of(), true);
        a.changePassword(utf8("correct horse"), utf8("another horse"));
        assertTrue(s.runUntil(() -> !a.sending(), 7_200_000));
        assertEquals("SENT", a.sent().get(0).state().name());
        fetch(s, b);
        assertEquals(1, b.messages(bob).size());
        a.lock();
        refused(Reason.WRONG_PASSWORD, () -> a.unlock(utf8("correct horse")));
        a.unlock(utf8("another horse"));
        assertEquals("text", Mime.parse(a.sentContent(a.sent().get(0).id())).text().strip());

        // without one, and with one again
        byte[] key = new byte[32];
        R.nextBytes(key);
        refused(Reason.WRONG_PASSWORD, () -> a.removePassword(utf8("correct horse"), key));
        a.removePassword(utf8("another horse"), key);
        assertFalse(a.status().password());
        a.lock();
        assertTrue(a.unlockWithKey(key::clone));
        a.changePassword(new byte[0], utf8("correct horse"));
        a.lock();
        a.unlock(utf8("correct horse"));
        assertEquals(1, a.sent().size());
    }

    @Test
    void settingsAndDocumentsOfTheApplicationAreKept() throws Exception {
        a = client("a");
        a.setup(utf8("correct horse"));
        assertEquals(new Settings(true, 30, RelayMode.AUTO, true, false), a.settings());
        a.setRelays(RelayMode.ALWAYS);
        a.setDelayDeletions(false);
        a.setConfirmDelivery(true);
        a.setKeepSentContent(false, false);
        a.setAutoLockMinutes(0);
        a.setDocument("poll", Map.of("minutes", 60L));
        for (String own : new String[] {"state", "settings", "contacts", "seen", "sent", "sent/x", "mail/x"}) {
            assertThrows(IllegalArgumentException.class, () -> a.setDocument(own, Map.of()), own);
        }
        a.lock();
        a.unlock(utf8("correct horse"));
        assertEquals(new Settings(false, 0, RelayMode.ALWAYS, false, true), a.settings());
        assertEquals(RelayMode.ALWAYS, a.status().relays().mode(), "in effect before the node runs");
        assertEquals(Map.of("minutes", 60L), a.document("poll"));
        a.setDocument("poll", null);
        assertNull(a.document("poll"));
    }

    /** A long mail takes longer to send than the store stays open by itself (in 0.5.1 it counted as failed, though it arrived). */
    @Test
    void lockingDoesNotStopAMailOnItsWay() throws Exception {
        a = client("a", ClientConfig.AutoLock.STORE);
        a.startNode(net.addNode());
        Files.copy(tmp.resolve("a/node/destination.txt"), tmp.resolve("nodes.txt"));
        b = client("b");
        b.startNode(net.addNode());
        assertTrue(s.runUntil(() -> a.status().peers() > 0 && b.status().peers() > 0, 600_000));
        a.setup(utf8("correct horse"));
        b.setup(utf8("battery staple"));
        a.setAutoLockMinutes(0);
        b.setAutoLockMinutes(0);
        String alice = a.createIdentity("Alice").address().toString();
        String bob = b.createIdentity("Bob").address().toString();
        assertTrue(s.runUntil(() -> a.identity(alice).published() > 0 && b.identity(bob).published() > 0, 3_600_000));
        int arrived = 0;
        // before the recipient's key bundle is there, in the middle, and unlocked again before it is done
        for (int[] times : new int[][] {{0, 3_600_000}, {20_000, 3_600_000}, {20_000, 1_000}}) {
            String id = a.send(alice, bob, "手紙", "こんにちは", List.of(new Mime.Attachment("x.bin", null, random(40_000))), true);
            s.advance(times[0]);
            assertEquals(SentMail.State.SENDING, a.sent(id).state());
            a.lock();
            refused(Reason.LOCKED, () -> a.sent(id));
            s.advance(times[1]);
            a.unlock(utf8("correct horse"));
            assertEquals(times[1] > 60_000 ? SentMail.State.SENT : SentMail.State.SENDING, a.sent().get(0).state(), () -> error(a, id));
            if (times[1] < 60_000) {
                refused(Reason.BUSY, () -> a.retry(id));
            }
            assertTrue(s.runUntil(() -> state(a, id) == SentMail.State.SENT, 3_600_000), () -> error(a, id));
            s.advance(60_000);
            assertFalse(a.sending());
            fetch(s, b);
            assertEquals(++arrived, b.messages(bob).size(), "once");
        }
        assertEquals(alice, a.identities().get(0).address().toString(), "the keys and the state are as they were");
        String back = b.send(bob, alice, "Re", "x", List.of(), true);
        assertTrue(s.runUntil(() -> state(b, back) == SentMail.State.SENT, 3_600_000));
        fetch(s, a);
        assertEquals(1, a.messages(alice).size());
    }

    private static byte[] random(int n) {
        byte[] b = new byte[n];
        R.nextBytes(b);
        return b;
    }

    /** How far a long mail is shows at both ends without a single datagram for it, and it can be stopped. */
    @Test
    void aLongMailShowsHowFarItIsAndCanBeStopped() throws Exception {
        a = client("a", ClientConfig.AutoLock.STORE);
        a.startNode(net.addNode());
        Files.copy(tmp.resolve("a/node/destination.txt"), tmp.resolve("nodes.txt"));
        b = client("b");
        b.startNode(net.addNode());
        assertTrue(s.runUntil(() -> a.status().peers() > 0 && b.status().peers() > 0, 600_000));
        a.setup(utf8("correct horse"));
        b.setup(utf8("battery staple"));
        a.setAutoLockMinutes(0);
        b.setAutoLockMinutes(0);
        String alice = a.createIdentity("Alice").address().toString();
        String bob = b.createIdentity("Bob").address().toString();
        assertTrue(s.runUntil(() -> a.identity(alice).published() > 0 && b.identity(bob).published() > 0, 3_600_000));
        String first = b.send(bob, alice, "hello", "x", List.of(), true);
        assertTrue(s.runUntil(() -> state(b, first) == SentMail.State.SENT, 3_600_000));
        fetch(s, a); // now Alice may send a long one

        String id = a.send(alice, bob, "手紙", "x", List.of(new Mime.Attachment("x.bin", null, random(500_000))), true);
        assertTrue(s.runUntil(() -> stored(a, id) >= 20, 3_600_000));
        SentMail.Progress p = a.sent(id).recipients().get(0).progress();
        assertTrue(p.of() > 70 && p.of() < 90, "" + p);
        assertEquals(p.stored(), a.storedParts());
        // it goes on behind the lock, and so does the count
        a.lock();
        s.advance(20_000);
        a.unlock(utf8("correct horse"));
        assertTrue(stored(a, id) > p.stored());
        int stored = stored(a, id);
        a.cancel(id);
        assertEquals(SentMail.State.FAILED, a.sent(id).state());
        assertEquals("cancelled", a.sent(id).error());
        assertFalse(a.sending());
        assertEquals(0, a.storedParts());
        a.cancel(id); // does nothing
        s.advance(3_600_000);
        fetch(s, b);
        assertEquals(0, b.messages(bob).size());
        touch(tmp.resolve("b/mail/files"), s.now());
        long before = net.delivered() + net.lost();
        i2p.tegami.core.MailClient.Incoming i = b.incoming(bob).get(0);
        assertEquals(before, net.delivered() + net.lost());
        assertEquals(p.of(), i.of());
        assertTrue(i.have() >= 20 && i.have() <= stored + 30, "no more went out than were under way: " + i);
        assertEquals("cancelled", a.sent(id).error(), "what was under way does not change it");
        assertFalse(i.stalled());
        s.advance(3 * 3_600_000);
        assertTrue(b.incoming(bob).get(0).stalled());
        b.dropIncoming(bob, i.msid().toHex());
        assertEquals(List.of(), b.incoming(bob));
        b.dropIncoming(bob, "00".repeat(32)); // does nothing
        fetch(s, b);
        assertEquals(List.of(), b.incoming(bob), "nor does it come back");

        // sent again at once, while some of the first are still under way
        a.retry(id);
        assertTrue(s.runUntil(() -> stored(a, id) >= 5, 3_600_000));
        a.cancel(id);
        a.retry(id);
        assertTrue(s.runUntil(() -> state(a, id) != SentMail.State.SENDING, 7_200_000));
        assertEquals(SentMail.State.SENT, a.sent(id).state(), () -> error(a, id));
        assertNull(a.sent(id).recipients().get(0).progress());
        fetch(s, b);
        assertEquals(1, b.messages(bob).size());
        touch(tmp.resolve("b/mail/files"), s.now());
        b.incoming(bob);
        s.advance(86_400_000);
        assertEquals(List.of(), b.incoming(bob), "nothing came of the others for a day");

        // one that is given up while it still comes stays away, and the next one arrives
        String third = a.send(alice, bob, "三", "x", List.of(new Mime.Attachment("x.bin", null, random(300_000))), true);
        assertTrue(s.runUntil(() -> stored(a, third) >= 15, 3_600_000));
        assertTrue(s.runUntil(() -> {
            try {
                b.check(); // again if one found nothing: datagrams get lost
                return !b.incoming(bob).isEmpty();
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        }, 3_600_000));
        b.dropIncoming(bob, b.incoming(bob).get(0).msid().toHex());
        assertTrue(s.runUntil(() -> state(a, third) == SentMail.State.SENT, 7_200_000));
        fetch(s, b);
        assertEquals(List.of(), b.incoming(bob));
        assertEquals(1, b.messages(bob).size());
        String fourth = a.retry(third);
        assertTrue(s.runUntil(() -> state(a, fourth) == SentMail.State.SENT, 7_200_000));
        fetch(s, b);
        assertEquals(2, b.messages(bob).size());
    }

    /** The files have the time of this computer, not that of the simulation. */
    private static void touch(Path dir, long millis) throws java.io.IOException {
        try (java.util.stream.Stream<Path> files = Files.list(dir)) {
            for (Path f : files.toList()) {
                Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(millis));
            }
        }
    }

    private static int stored(TegamiClient c, String id) {
        try {
            SentMail.Progress p = c.sent(id).recipients().get(0).progress();
            return p == null ? 0 : p.stored();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
