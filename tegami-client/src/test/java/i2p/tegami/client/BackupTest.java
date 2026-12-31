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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.client.ClientException.Reason;
import i2p.tegami.core.MailConfig;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.transport.VirtualScheduler;
import i2p.tegami.transport.sim.NetworkConditions;
import i2p.tegami.transport.sim.SimNetwork;

/** Backups, and moving to another device, on a simulated network. */
class BackupTest {
    private static final byte[] PW = utf8("correct horse");
    final VirtualScheduler s = new VirtualScheduler(1_797_400_000_000L);
    final SimNetwork net = new SimNetwork(s, NetworkConditions.I2P_LIKE, 11);
    @TempDir
    Path tmp;
    private final List<TegamiClient> all = new ArrayList<>();
    private TegamiClient a;
    private TegamiClient b;
    private String alice;
    private String bob;

    private TegamiClient client(String name, Duration poll) throws Exception {
        TegamiClient c = new TegamiClient(new ClientConfig(tmp.resolve(name), tmp.resolve("nodes.txt"), 0, poll,
                ClientConfig.AutoLock.STORE, TegamiClientTest::cheap, ProtocolParams.DEFAULT, MailConfig.DEFAULT), s);
        c.startNode(net.addNode());
        if (all.isEmpty()) {
            Files.copy(tmp.resolve(name + "/node/destination.txt"), tmp.resolve("nodes.txt"));
        }
        all.add(c);
        return c;
    }

    @BeforeEach
    void two() throws Exception {
        a = client("a", null);
        b = client("b", null);
        assertTrue(s.runUntil(() -> a.status().peers() > 0 && b.status().peers() > 0, 600_000));
        for (TegamiClient c : all) {
            c.setup(PW);
            c.setAutoLockMinutes(0);
        }
        alice = a.createIdentity("Alice").address().toString();
        bob = b.createIdentity("Bob").address().toString();
        published(a, alice);
        published(b, bob);
    }

    @AfterEach
    void close() {
        all.forEach(TegamiClient::close);
    }

    private void published(TegamiClient c, String address) {
        assertTrue(s.runUntil(() -> c.identity(address).published() > 0, 3_600_000));
    }

    private void write(String subject) throws Exception {
        String id = a.send(alice, bob, subject, "x", List.of(), true);
        assertTrue(s.runUntil(() -> !a.sending(), 7_200_000));
        if (a.sent(id).state() == SentMail.State.FAILED) { // once in hundreds of times too many datagrams get lost
            a.retry(id);
            assertTrue(s.runUntil(() -> !a.sending(), 7_200_000));
        }
        assertEquals(SentMail.State.SENT, a.sent().get(0).state(), a.sent().get(0).error());
    }

    private void check(TegamiClient c) {
        TegamiClientTest.fetch(s, c);
    }

    private static List<String> subjects(TegamiClient c, String address) throws IOException {
        return c.messages(address).stream().map(MessageSummary::subject).distinct().sorted().toList();
    }

    private static SentMail.State state(TegamiClient c, String id, int recipient) {
        try {
            return c.sent(id).recipients().get(recipient).state();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static byte[] backup(TegamiClient c, boolean move) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        c.backup(PW, move, out);
        return out.toByteArray();
    }

    private static ByteArrayInputStream in(byte[] file) {
        return new ByteArrayInputStream(file);
    }

    @Test
    void movingToAnotherDevice() throws Exception {
        write("1");
        check(b);
        b.setSeen(bob, b.messages(bob).get(0).id(), true);
        b.putContact("Alice", alice);
        b.saveDraft(new Draft(null, 0, bob, true, alice, "", "", "unfinished", "x", null));
        b.setBlocked(bob, true);
        write("2, on its way");

        byte[] file = backup(b, true);
        assertTrue(b.status().movedAway());
        assertEquals(List.of("1"), subjects(b, bob), "what is there can still be read");
        check(b);
        assertEquals(List.of("1"), subjects(b, bob), "but nothing is fetched");
        refused(Reason.MOVED_AWAY, () -> b.send(bob, alice, "x", "x", List.of(), true));
        b.lock();
        assertFalse(b.status().movedAway());
        b.unlock(PW);
        assertTrue(b.status().movedAway(), "also after a restart");

        TegamiClient c = client("c", null);
        c.restore(PW, in(file));
        assertFalse(c.status().movedAway());
        assertTrue(c.status().unlocked());
        assertEquals(bob, c.identities().get(0).address().toString());
        assertEquals("Alice", c.contacts().get(0).name());
        assertEquals("unfinished", c.drafts().get(0).subject());
        assertEquals(List.of(bob), c.blocked());
        assertTrue(c.messages(bob).get(0).seen());
        published(c, bob);
        write("3, after it moved");
        check(c);
        assertEquals(List.of("1", "2, on its way", "3, after it moved"), subjects(c, bob));
        String id = c.send(bob, alice, "back", "x", List.of(), true);
        assertTrue(s.runUntil(() -> !c.sending(), 7_200_000));
        assertEquals(SentMail.State.SENT, c.sent(id).state());
        check(a);
        assertEquals(bob, a.messages(alice).get(0).signer());

        c.lock();
        refused(Reason.WRONG_PASSWORD, () -> c.unlock(utf8("not this one")));
        c.unlock(PW);
        refused(Reason.ALREADY_SET_UP, () -> c.restore(PW, in(file)));
    }

    /** The key that others encrypt to was made after the backup, and is lost: a new one takes its place. */
    @Test
    void anOldBackupGetsNewMail() throws Exception {
        byte[] file = backup(b, false);
        assertFalse(b.status().movedAway());
        write("before");
        check(b);
        assertEquals(1, b.messages(bob).size(), "a backup changes nothing");
        b.setWork(bob, 18); // which makes a new key
        published(b, bob);
        s.advance(600_000);
        b.close(); // and the computer is gone

        TegamiClient c = client("c", null);
        c.restore(PW, in(file));
        published(c, bob);
        s.advance(25 * 3_600_000L); // Alice looks for a new bundle after a day
        write("after");
        check(c);
        // the lost one had no time to take the other off the network
        assertTrue(subjects(c, bob).contains("after"), subjects(c, bob).toString());
    }

    /** The new keys of a store that comes back must not show which addresses belong together: their bundles are public. */
    @Test
    void addressesOfARestoredStoreGetTheirKeysOneAfterTheOther() throws Exception {
        String carol = b.createIdentity("Carol").address().toString();
        String dave = b.createIdentity("Dave").address().toString();
        published(b, dave);
        byte[] file = backup(b, true);
        TegamiClient c = client("c", null);
        long start = s.now();
        c.restore(PW, in(file));
        assertEquals(1, renewed(c, start).size(), "one at once");
        c.lock(); // until both of the others are due
        s.advance(86_400_000L);
        c.unlock(PW);
        assertEquals(2, renewed(c, start).size(), "still one at a time");
        assertTrue(s.runUntil(() -> renewed(c, start).size() == 3, TegamiClient.RENEW_APART_MOST_MS));
        List<Long> from = renewed(c, start);
        assertTrue(from.get(1) - from.get(0) >= TegamiClient.RENEW_APART_LEAST_MS, "" + from);
        assertTrue(from.get(2) - from.get(1) >= TegamiClient.RENEW_APART_LEAST_MS, "" + from);
        for (String x : List.of(bob, carol, dave)) {
            published(c, x);
        }
        s.advance(5 * TegamiClient.RENEW_APART_MOST_MS);
        assertEquals(from, renewed(c, start), "once each");
    }

    /** When the new keys were made, in order. */
    private static List<Long> renewed(TegamiClient c, long since) {
        return c.identities().stream().map(i -> i.newestKey().from()).filter(t -> t >= since).sorted().toList();
    }

    /** An app waits for that before it looks for mail by itself, so it must not depend on a first look. */
    @Test
    void relaysAreInUseBeforeAnythingWasSentOrFetched() throws Exception {
        TegamiClient c = client("c", null);
        client("d", null);
        assertTrue(s.runUntil(() -> c.status().relays().known() >= c.status().relays().needed(), 3_600_000));
        assertTrue(c.status().relays().inUse());
        c.setup(PW);
        c.setRelays(RelayMode.OFF);
        assertFalse(c.status().relays().inUse());
    }

    @Test
    void waitingCopiesGoOutOnceOnly() throws Exception {
        Recipients to = new Recipients(List.of(bob), List.of(), List.of(alice));
        String[] last = {null};
        do { // the blind copy is due after a minute at the earliest; if the first one had to be sent again, that may be too soon
            assertTrue(s.runUntil(() -> !a.sending(), 7_200_000)); // nor may an earlier one still be on its way below
            last[0] = a.send(alice, to, "x", "x", List.of(), true, null);
            assertTrue(s.runUntil(() -> state(a, last[0], 0) == SentMail.State.SENT, 7_200_000));
        } while (a.sent(last[0]).recipients().get(1).state() != SentMail.State.WAITING);
        String id = last[0];
        byte[] copy = backup(a, false);
        byte[] moved = backup(a, true);
        assertEquals(SentMail.State.WAITING, a.sent(id).recipients().get(1).state());

        TegamiClient c = client("c", null);
        c.restore(PW, in(copy));
        assertEquals("interrupted", c.sent(id).recipients().get(1).error(), "it goes out from where the backup was made");
        assertFalse(c.sending());
        c.close();
        TegamiClient d = client("d", null);
        d.restore(PW, in(moved));
        assertTrue(s.runUntil(() -> state(d, id, 1) == SentMail.State.SENT, 7_200_000));
        assertEquals(SentMail.State.WAITING, a.sent(id).recipients().get(1).state(), "not from here");
    }

    @Test
    void movingIsUndoneIfTheFileCannotBeWritten() throws Exception {
        a.send(alice, bob, "x", "x", List.of(), true);
        refused(Reason.BUSY, () -> backup(a, true));
        assertFalse(a.status().movedAway());
        assertTrue(s.runUntil(() -> !a.sending(), 7_200_000));
        assertThrows(IOException.class, () -> a.backup(PW, true, new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                throw new IOException("disk full");
            }
        }));
        assertFalse(a.status().movedAway());
        write("still from here");

        backup(b, true);
        backup(b, true); // the file was lost
        b.useHereAgain();
        assertFalse(b.status().movedAway());
        published(b, bob);
        write("again");
        check(b);
        assertTrue(subjects(b, bob).contains("again"));
    }

    @Test
    void whatIsNotRight() throws Exception {
        refused(Reason.WRONG_PASSWORD, () -> a.backup(utf8("not this one"), false, new ByteArrayOutputStream()));
        byte[] file = backup(a, false);
        a.lock();
        refused(Reason.LOCKED, () -> backup(a, false));

        TegamiClient c = client("c", null);
        refused(Reason.WRONG_PASSWORD, () -> c.restore(utf8("not this one"), in(file)));
        refused(Reason.BAD_BACKUP, () -> c.restore(PW, in(utf8("something else"))));
        byte[] cut = java.util.Arrays.copyOf(file, file.length - 100);
        ClientException e = assertThrows(ClientException.class, () -> c.restore(PW, in(cut)));
        assertTrue(e.reason() == Reason.BAD_BACKUP || e.reason() == Reason.WRONG_PASSWORD, "one piece only is the first, too");
        byte[] newer = file.clone();
        newer[4]++;
        refused(Reason.NEWER_BACKUP, () -> c.restore(PW, in(newer)));
        assertFalse(c.status().initialized());
        c.restore(PW, in(file));
        assertTrue(c.status().unlocked());

        // a store without a password gets one for the file, and has it when it is restored
        TegamiClient d = client("d", null);
        byte[] key = new byte[32];
        d.setupWithKey(key.clone());
        refused(Reason.PASSWORD_TOO_SHORT, () -> d.backup(utf8("short"), false, new ByteArrayOutputStream()));
        byte[] other = backup(d, false);
        TegamiClient f = client("f", null);
        f.restore(PW, in(other));
        assertTrue(f.status().password());
    }

    /** Desktops look for mail by themselves; what was being fetched then is in the one copy or the other. */
    @Test
    void movingWhileMailIsFetched() throws Exception {
        TegamiClient c = client("c", Duration.ofMinutes(2));
        c.setup(PW);
        c.setAutoLockMinutes(0);
        bob = c.createIdentity("Carol").address().toString();
        published(c, bob);
        for (int i = 0; i < 6; i++) {
            write("" + i);
            s.advance(java.util.concurrent.ThreadLocalRandom.current().nextLong(20_000));
        }
        byte[] file = backup(c, true);
        TegamiClient d = client("d", null);
        d.restore(PW, in(file));
        published(d, bob);
        s.advance(600_000);
        check(d);
        assertEquals(List.of("0", "1", "2", "3", "4", "5"), subjects(d, bob));
    }
}
