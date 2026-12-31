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

import static i2p.tegami.client.TegamiClientTest.refused;
import static i2p.tegami.client.TegamiClientTest.utf8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.client.ClientException.Reason;
import i2p.tegami.client.SentMail.Kind;
import i2p.tegami.client.SentMail.State;
import i2p.tegami.core.HeaderFilter;
import i2p.tegami.core.LocalStore;
import i2p.tegami.core.MailConfig;
import i2p.tegami.crypto.Address;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.transport.VirtualScheduler;
import i2p.tegami.transport.sim.NetworkConditions;
import i2p.tegami.transport.sim.SimNetwork;

/** Mail to several: To, Cc and Bcc, and copies that wait. */
class SeveralRecipientsTest {
    private final VirtualScheduler s = new VirtualScheduler(1_800_000_000_000L);
    private final SimNetwork net = new SimNetwork(s, new NetworkConditions(10, 100, 0), 7);
    @TempDir
    Path tmp;
    private SimNetwork.SimTransport router;
    private TegamiClient a;
    private TegamiClient b;
    private String alice;
    private String bob;
    private String carol;
    private String dave;
    private String erin;

    @BeforeEach
    void start() throws Exception {
        a = client("a");
        router = net.addNode();
        a.startNode(router);
        Files.copy(tmp.resolve("a/node/destination.txt"), tmp.resolve("nodes.txt"));
        b = client("b");
        b.startNode(net.addNode());
        assertTrue(s.runUntil(() -> a.status().peers() > 0 && b.status().peers() > 0, 600_000));
        a.setup(utf8("correct horse"));
        b.setup(utf8("battery staple"));
        a.setAutoLockMinutes(0);
        b.setAutoLockMinutes(0);
        alice = a.createIdentity("Alice").address().toString();
        bob = b.createIdentity("Bob").address().toString();
        carol = b.createIdentity("Carol").address().toString();
        dave = b.createIdentity("Dave").address().toString();
        erin = b.createIdentity("Erin").address().toString();
        assertTrue(s.runUntil(() -> a.identity(alice).published() > 0
                && b.identities().stream().allMatch(i -> i.published() > 0), 3_600_000));
    }

    @AfterEach
    void close() {
        a.close();
        b.close();
    }

    private TegamiClient client(String name) {
        return new TegamiClient(new ClientConfig(tmp.resolve(name), tmp.resolve("nodes.txt"), 0, null,
                ClientConfig.AutoLock.SCREEN, TegamiClientTest::cheap, ProtocolParams.DEFAULT, MailConfig.DEFAULT), s);
    }

    private String send(Recipients to) throws Exception {
        return a.send(alice, to, "Dinner", "At eight?", List.of(), true, null);
    }

    private static List<State> states(TegamiClient c, String id) throws Exception {
        return c.sent(id).recipients().stream().map(SentMail.Recipient::state).toList();
    }

    private void done(String id) {
        assertTrue(s.runUntil(() -> {
            try {
                return a.sent(id).state() != State.SENDING;
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        }, 3_600_000));
    }

    /** Without waiting, in which blind copies would come. */
    private List<MessageSummary> gotSoFar(String who) throws Exception {
        assertTrue(s.runUntil(b.check()::isDone, 3_600_000));
        return b.messages(who);
    }

    private List<MessageSummary> got(String who) throws Exception {
        TegamiClientTest.fetch(s, b);
        return b.messages(who);
    }

    private byte[] only(String who) throws Exception {
        List<MessageSummary> all = got(who);
        assertEquals(1, all.size());
        return b.message(who, all.get(0).id()).message();
    }

    @Test
    void eachGetsACopyAndNobodyLearnsOfBlindOnes() throws Exception {
        String id = send(new Recipients(List.of(bob + "@tegami"), List.of(carol, bob), List.of(dave, erin, carol)));
        SentMail m = a.sent(id);
        assertEquals(List.of(Kind.TO, Kind.CC, Kind.BCC, Kind.BCC),
                m.recipients().stream().map(SentMail.Recipient::kind).toList(), "each once");
        assertEquals(List.of(State.SENDING, State.SENDING, State.WAITING, State.WAITING), states(a, id));
        assertTrue(m.recipients().get(2).due() >= s.now() + 60_000);
        s.advance(55_000);
        assertEquals(List.of(State.SENT, State.SENT, State.WAITING, State.WAITING), states(a, id));
        assertEquals(State.SENDING, a.sent(id).state());
        assertTrue(a.sending());
        // looking takes a while, in which the first of them may be due
        assertTrue(gotSoFar(dave).isEmpty() || states(a, id).get(2) != State.WAITING);
        assertTrue(gotSoFar(erin).isEmpty() || states(a, id).get(3) != State.WAITING);
        done(id);
        assertEquals(State.SENT, a.sent(id).state());
        assertFalse(a.sending());

        List<byte[]> copies = List.of(only(bob), only(carol), only(dave), only(erin));
        for (byte[] c : copies) {
            assertEquals(List.of(bob), Mime.addresses(Mime.parse(c).to()));
            assertEquals(List.of(carol), Mime.addresses(Mime.parse(c).cc()));
            String all = new String(c, StandardCharsets.ISO_8859_1);
            // with the colon: the letters alone can be in any address
            assertFalse(all.contains(dave) || all.contains(erin) || all.toLowerCase().contains("bcc:"), all);
            assertEquals(HeaderFilter.header(copies.get(0), "references"), HeaderFilter.header(c, "references"));
        }
        assertNotEquals(HeaderFilter.header(copies.get(0), "message-id"), HeaderFilter.header(copies.get(1), "message-id"));

        // an answer to all belongs to the same conversation for each
        MessageSummary at = b.messages(bob).get(0);
        String answer = b.send(bob, new Recipients(List.of(alice), List.of(carol), List.of()), "Re: Dinner", "Yes.",
                List.of(), true, new TegamiClient.Answered(bob, at.id()));
        assertTrue(s.runUntil(() -> !b.sending(), 3_600_000));
        assertEquals(State.SENT, b.sent(answer).state());
        assertEquals(2, got(carol).size());
        byte[] seen = b.message(carol, b.messages(carol).get(0).id()).message();
        assertEquals("Yes.", Mime.parse(seen).text());
        String thread = HeaderFilter.header(copies.get(1), "references");
        assertEquals(thread + " " + HeaderFilter.header(copies.get(0), "message-id"), HeaderFilter.header(seen, "references"));
        assertEquals(HeaderFilter.header(copies.get(0), "message-id"), HeaderFilter.header(seen, "in-reply-to"));
    }

    @Test
    void blindCopiesAlone() throws Exception {
        String id = send(new Recipients(List.of(), List.of(), List.of(dave, erin)));
        s.advance(55_000);
        assertEquals(List.of(State.SENT, State.WAITING), states(a, id), "the first tells nobody anything");
        done(id);
        assertNull(Mime.parse(only(erin)).to());
    }

    @Test
    void whatWaitsGoesOutAfterAStop() throws Exception {
        String id = send(new Recipients(List.of(bob), List.of(), List.of(dave, erin)));
        s.advance(55_000);
        a.lock();
        s.advance(3_600_000);
        assertTrue(got(dave).isEmpty() && got(erin).isEmpty());
        a.close();
        a = client("a");
        a.startNode(net.addNode());
        assertTrue(s.runUntil(() -> a.status().peers() > 0, 600_000));
        a.unlock(utf8("correct horse"));
        a.setKeepSentContent(false, true);
        assertEquals(List.of(State.SENT, State.SENDING, State.WAITING), states(a, id), "not both at once");
        assertTrue(a.sent(id).kept(), "still needed");
        done(id);
        assertEquals(List.of(State.SENT, State.SENT, State.SENT), states(a, id));
        assertFalse(a.sent(id).kept());
        assertEquals(1, got(dave).size());
        assertEquals(1, got(erin).size());
        assertEquals(1, got(bob).size());
    }

    /** Sent together, blind copies would tell the storage nodes that they belong together. */
    @Test
    void blindCopiesDoNotGoOutTogetherWhenTheRouterIsBack() throws Exception {
        String id = send(new Recipients(List.of(bob), List.of(), List.of(carol, dave, erin)));
        s.advance(55_000);
        assertEquals(List.of(State.SENT, State.WAITING, State.WAITING, State.WAITING), states(a, id));
        router.setRouter(false);
        s.advance(3_600_000);
        router.setRouter(true);
        s.advance(1_000);
        assertEquals(2, states(a, id).stream().filter(x -> x == State.WAITING).count());
        done(id);
        assertEquals(List.of(State.SENT, State.SENT, State.SENT, State.SENT), states(a, id));
    }

    @Test
    void whatWaitsIsNotSentOnceItIsDeleted() throws Exception {
        String id = send(new Recipients(List.of(bob), List.of(), List.of(dave)));
        s.advance(55_000);
        a.deleteSent(id);
        assertFalse(a.sending());
        s.advance(3_600_000);
        assertEquals(1, got(bob).size());
        assertTrue(got(dave).isEmpty());
        assertTrue(a.sent().isEmpty());
    }

    @Test
    void oneThatCannotBeReachedIsTriedAgainAlone() throws Exception {
        TegamiClient c = client("c"); // its bundle is not in the network yet
        c.setup(utf8("staple battery"));
        String frank = c.createIdentity("Frank").address().toString();
        String id = send(new Recipients(List.of(bob, frank), List.of(carol), List.of()));
        done(id);
        assertEquals(List.of(State.SENT, State.FAILED, State.SENT), states(a, id));
        assertEquals(State.FAILED, a.sent(id).state());
        assertTrue(a.sent(id).error().contains("bundle"), a.sent(id).error());
        c.startNode(net.addNode());
        assertTrue(s.runUntil(() -> c.identity(frank).published() > 0, 3_600_000));
        a.retry(id);
        assertEquals(List.of(State.SENT, State.SENDING, State.SENT), states(a, id));
        done(id);
        assertEquals(State.SENT, a.sent(id).state());
        assertEquals(1, got(bob).size(), "not twice");
        c.close();
    }

    @Test
    void tooLargeForOneIsSentToNobody() throws Exception {
        // Bob has written to Alice, so that she may send him much; Carol has not
        b.send(bob, alice, "hello", "x", List.of(), true);
        assertTrue(s.runUntil(() -> !b.sending(), 3_600_000));
        assertTrue(s.runUntil(a.check()::isDone, 3_600_000));
        byte[] noise = new byte[300_000];
        new Random(1).nextBytes(noise);
        List<Mime.Attachment> big = List.of(new Mime.Attachment("noise", null, noise));
        refused(Reason.TOO_LARGE_FIRST_MAIL, () -> a.send(alice, new Recipients(List.of(bob), List.of(carol), List.of()),
                "big", "", big, true, null));
        assertTrue(a.sent().isEmpty());
        assertFalse(a.sending());
        s.advance(600_000);
        assertTrue(got(bob).isEmpty());
        String id = a.send(alice, bob, "big", "", big, true);
        done(id);
        assertEquals(State.SENT, a.sent(id).state(), a.sent(id).error());
    }

    @Test
    void howMany() throws Exception {
        refused(Reason.BAD_ADDRESS, () -> send(new Recipients(List.of(), List.of(), List.of())));
        refused(Reason.BAD_ADDRESS, () -> send(new Recipients(List.of(bob), List.of("carol"), List.of())));
        List<String> many = new ArrayList<>();
        byte[] h = new byte[32];
        for (int i = 0; i <= Recipients.MAX; i++) {
            h[0] = (byte) i;
            many.add(Address.fromHash(h).toString());
        }
        refused(Reason.TOO_MANY_RECIPIENTS, () -> send(new Recipients(many, List.of(), List.of())));
    }

    @Test
    void aMailProgramsBlindCopies() throws Exception {
        String head = "From: " + alice + "@tegami\r\nTo: Bob <" + bob.toUpperCase() + "@TEGAMI>,\r\n \"" + erin
                + "x\" <nobody@example.com>\r\nCc: " + carol + "@tegami\r\nSubject: x\r\n\r\ntext\r\n";
        Recipients r = Recipients.of(List.of(dave + "@tegami", carol, bob, erin), utf8(head));
        assertEquals(new Recipients(List.of(bob), List.of(carol), List.of(dave + "@tegami", erin)), r);
        String id = a.sendMessage(alice, alice, r, utf8(head), "x", true);
        done(id);
        assertTrue(Mime.parse(only(dave)).to().contains("Bob"));
        assertTrue(HeaderFilter.header(only(carol), "references").endsWith("@tegami>"));
    }

    /** Records written until 0.3.1 say of their only recipient what each now says for itself. */
    @Test
    void recordsOfOlderVersionsAreRead() throws Exception {
        a.close();
        String id = "0123456789abcdef0123456789abcdef";
        try (LocalStore store = LocalStore.open(tmp.resolve("a/mail"), utf8("correct horse"), new java.security.SecureRandom())) {
            Map<String, Object> old = new LinkedHashMap<>();
            old.put("from", alice);
            old.put("to", bob);
            old.put("subject", "old");
            old.put("signed", true);
            old.put("message", "eA==");
            old.put("time", 1_799_999_000_000L);
            old.put("status", "sending");
            store.write("sent/" + id, utf8(Json.write(old)));
        }
        a = client("a");
        a.unlock(utf8("correct horse"));
        SentMail m = a.sent().get(0);
        assertEquals(bob, m.to());
        assertEquals(Kind.TO, m.recipients().get(0).kind());
        assertEquals(State.FAILED, m.state());
        assertEquals("interrupted", m.error());
        assertTrue(m.kept());
        assertEquals(m, a.sent(id));
    }

    /** After a key was replaced: those chosen are told, each at a time of its own within a day, and of nobody else. */
    @Test
    void aReplacedKeyIsToldOnlyToThoseChosen() throws Exception {
        done(send(new Recipients(List.of(bob), List.of(carol), List.of(dave))));
        a.putContact("Bobby", bob);
        String anonymous = a.send(null, new Recipients(List.of(erin), List.of(), List.of()), "x", "y", List.of(), false, null);
        done(anonymous);
        TegamiClientTest.refused(ClientException.Reason.WRONG_PASSWORD,
                () -> a.replaceSigningKey(alice, utf8("something else"), null));
        assertEquals(0, a.identity(alice).replaced());
        s.advance(1000);
        a.replaceSigningKey(alice, utf8("correct horse"), null);
        assertEquals(s.now(), a.identity(alice).replaced());
        assertTrue(s.runUntil(() -> a.identity(alice).published() > 0, 3_600_000));
        List<TegamiClient.Correspondent> people = a.correspondents(alice);
        assertEquals("Bobby", people.get(0).name());
        assertEquals(java.util.Set.of(bob, carol, dave), new java.util.HashSet<>(people.stream()
                .map(TegamiClient.Correspondent::address).toList()), "Erin must not learn who wrote to her");

        a.setBlocked(carol, true);
        assertEquals(2, a.correspondents(alice).size(), "one who is blocked is not told");

        String id = a.tell(alice, List.of(bob, dave), "New key", "It is me.");
        List<Long> due = a.sent(id).recipients().stream().map(SentMail.Recipient::due).toList();
        assertTrue(due.stream().allMatch(d -> d >= s.now() + 60_000 && d <= s.now() + TegamiClient.TELL_SPREAD_MS));
        assertNotEquals(due.get(0), due.get(1));
        s.advance(59_000);
        assertEquals(List.of(State.WAITING, State.WAITING), states(a, id));
        assertTrue(s.runUntil(() -> stateOf(a, id) == State.SENT, TegamiClient.TELL_SPREAD_MS + 3_600_000));
        assertEquals(1, got(carol).size());
        List<MessageSummary> bobs = got(bob); // both at once, in any order
        assertEquals(2, bobs.size());
        MessageSummary m = bobs.stream().filter(x -> x.subject().equals("New key")).findFirst().orElseThrow();
        byte[] raw = b.message(bob, m.id()).message();
        assertEquals(alice, b.message(bob, m.id()).signer().toString());
        assertNull(HeaderFilter.unproven(raw));
        assertFalse(new String(raw, StandardCharsets.ISO_8859_1).contains(dave));
        assertNull(HeaderFilter.header(raw, "references"), "nothing says that there are others");
    }

    private static State stateOf(TegamiClient c, String id) {
        try {
            return c.sent(id).state();
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    /** A phone sleeps, and a program is open for half an hour a day: they are told all the same, and never together. */
    @Test
    void tellingGoesOnInAProgramThatIsSeldomOpen() throws Exception {
        String id = a.tell(alice, List.of(bob, carol, dave, erin), "New key", "It is me.");
        for (int day = 0; day < 5 && stateOf(a, id) != State.SENT; day++) {
            s.advance(1_800_000);
            boolean soon = a.sent(id).recipients().stream().anyMatch(r -> r.state() == State.SENDING
                    || r.state() == State.WAITING && r.due() <= s.now() + TegamiClient.BCC_SPREAD_MS);
            assertEquals(soon, a.sending(), "copies that wait for hours keep no device awake");
            a.lock();
            s.advance(23 * 3_600_000L + 1_800_000);
            a.unlock(utf8("correct horse"));
        }
        assertEquals(State.SENT, stateOf(a, id));
        for (String who : List.of(bob, carol, dave, erin)) {
            assertEquals(1, got(who).size());
        }
    }

    /** With nothing but the paper, on another device. */
    @Test
    void anAddressIsBroughtBackElsewhere() throws Exception {
        String copy = a.reserveCopy(alice, utf8("correct horse")).grouped();
        TegamiClientTest.refused(ClientException.Reason.ADDRESS_HERE, () -> a.recoverIdentity("x", copy));
        TegamiClientTest.refused(ClientException.Reason.BAD_COPY, () -> b.recoverIdentity("x", copy + "a"));
        assertEquals(alice, b.addressOf(copy));
        TegamiClientTest.refused(ClientException.Reason.OTHER_COPY,
                () -> b.replaceSigningKey(bob, utf8("battery staple"), copy));
        a.checkReserveCopy(alice, copy, true);
        TegamiClientTest.refused(ClientException.Reason.NO_RESERVE_KEY,
                () -> a.replaceSigningKey(alice, utf8("correct horse"), null));
        s.advance(1000);
        assertEquals("Al", b.recoverIdentity("Al", copy).name());
        assertTrue(s.runUntil(() -> b.identity(alice).published() > 0, 3_600_000));
        String id = b.send(alice, new Recipients(List.of(bob), List.of(), List.of()), "Back", "Hi", List.of(), true, null);
        assertTrue(s.runUntil(() -> !b.sending(), 3_600_000));
        assertEquals(State.SENT, b.sent(id).state());
        assertEquals(alice, b.message(bob, got(bob).get(0).id()).signer().toString());

        assertFalse(a.replacedElsewhere(alice));
        a.republish(alice);
        assertTrue(s.runUntil(() -> a.replacedElsewhere(alice), 3_600_000));
        a.replaceSigningKey(alice, utf8("correct horse"), copy);
        assertFalse(a.replacedElsewhere(alice));
    }
}
