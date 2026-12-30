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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.crypto.Bytes;
import i2p.tegami.dht.MemoryPacketStore;
import i2p.tegami.protocol.Mailboxes;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.transport.sim.NetworkConditions;

/** Mail the user does not take, and more work for those who write to the public mailbox. */
class UnwantedMailTest {
    static final long DAY = 86_400_000L;
    @TempDir
    Path tmp;
    MailNet net = new MailNet(NetworkConditions.PERFECT, 7, 8, MailConfig.DEFAULT);
    MailClient alice;
    MailClient bob;
    Identity a;
    Identity b;

    @BeforeEach
    void two() throws Exception {
        alice = net.client(tmp.resolve("alice"), 0);
        bob = net.client(tmp.resolve("bob"), 1);
        a = alice.createIdentity("Alice");
        b = bob.createIdentity("Bob");
        net.await(alice.publishBundle(a));
        net.await(bob.publishBundle(b));
    }

    static byte[] mail(String body) {
        return ("Subject: s\r\n\r\n" + body).getBytes(StandardCharsets.UTF_8);
    }

    /** The least work of the entries in Bob's public mailbox of today. */
    int work() {
        int least = Integer.MAX_VALUE;
        for (MemoryPacketStore s : net.stores) {
            least = Math.min(least, s.index(Mailboxes.pub(b.ah(), Protocol.epoch(net.scheduler.now()))).stream()
                    .mapToInt(e -> e.pow().difficulty()).min().orElse(Integer.MAX_VALUE));
        }
        return least;
    }

    /** For a program that answers whoever writes: it must not read a mailbox for each of them for half a year. */
    @Test
    void whoeverWasAnsweredCanBeForgotten() throws Exception {
        bob.setOffersPrivateMailbox(false);
        for (int i = 1; i <= 2; i++) {
            assertFalse(net.await(alice.send(a, b.address(), mail("question " + i), true)).privateMailbox());
            assertEquals(1, net.await(bob.poll(b)).size());
            assertTrue(net.await(bob.send(b, a.address(), mail("answer " + i), true)).privateMailbox(), "hers was offered");
            assertEquals(1, net.await(alice.poll(a)).size());
            assertFalse(bob.contact(b, a.address()).watchesMyPair(MailConfig.DEFAULT, net.scheduler.now()));
            bob.forget(b, a.address());
            assertNull(bob.contact(b, a.address()));
        }
        bob.forget(b, a.address()); // does nothing

        // but one who was offered a private mailbox goes on using it
        bob.setOffersPrivateMailbox(true);
        net.await(bob.send(b, a.address(), mail("from now on"), true));
        assertEquals(1, net.await(alice.poll(a)).size());
        bob.forget(b, a.address());
        assertTrue(net.await(alice.send(a, b.address(), mail("question 3"), true)).privateMailbox());
        assertEquals(1, net.await(bob.poll(b)).size());
    }

    @Test
    void unwantedMailIsDroppedAndTheSenderSeesNoDifference() throws Exception {
        bob.setUnwanted((id, signer) -> signer == null || signer.equals(a.address()));
        MailClient.SendResult signed = net.await(alice.send(a, b.address(), mail("one"), true));
        MailClient.SendResult anonymous = net.await(alice.send(null, b.address(), mail("two"), false));
        assertEquals(List.of(), net.await(bob.poll(b)));
        assertEquals(List.of(), bob.messages(b));
        net.run(60_000);
        assertArrayEquals(new int[] {0, 0}, net.dhtMail(), "deleted as if it had been read");
        assertTrue(net.await(alice.delivered(signed.keys(), signed.dvs())));
        assertTrue(net.await(alice.delivered(anonymous.keys(), anonymous.dvs())));
        assertNull(bob.contact(b, a.address()), "nothing is kept of the sender");

        bob.setUnwanted((id, signer) -> signer == null);
        net.await(alice.send(a, b.address(), mail("three"), true));
        net.await(alice.send(null, b.address(), mail("four"), false));
        assertEquals(1, net.await(bob.poll(b)).size());
        assertTrue(bob.messages(b).get(0).text().contains("three"));
    }

    @Test
    void moreWorkIsAskedForWithoutLosingMailOfThoseWhoDoNotKnowYet() throws Exception {
        net.await(alice.send(a, b.address(), mail("before"), true)); // Alice now has the bundle that asks for 16
        assertEquals(16, work());
        assertEquals(1, net.await(bob.poll(b)).size());

        net.run(1000);
        bob.changePow(b, 18);
        net.await(bob.publishBundle(b));
        net.await(alice.send(a, b.address(), mail("with the old bundle"), true));
        assertEquals(16, work());
        assertEquals(1, net.await(bob.poll(b)).size());

        // who has no bundle gets the new one, though the old one had not expired
        net.run(DAY + 3_600_000L);
        net.await(alice.send(a, b.address(), mail("a day later"), true));
        net.await(alice.send(null, b.address(), mail("anonymous"), false));
        assertEquals(18, alice.contact(a, b.address()).bundle.pow());
        assertEquals(18, work());
        assertEquals(2, net.await(bob.poll(b)).size());

        // from then on, less is not enough
        net.run(2 * DAY);
        Contact c = alice.contact(a, b.address());
        Identity as16 = new Identity("Bob", b.signingKey(), b.reserveKey(), null, 16, b.keys(), 0);
        c.bundle = as16.bundle(MailNet.R);
        c.bundleFetched = net.scheduler.now();
        net.await(alice.send(a, b.address(), mail("too cheap"), true));
        assertEquals(16, work());
        assertEquals(0, net.await(bob.poll(b)).size());

        // asking for less counts at once, for what is there already too
        bob.changePow(b, 16);
        assertEquals(1, net.await(bob.poll(b)).size());
    }

    @Test
    void aChangeThatWasNotPublishedIsPublishedLater() throws Exception {
        net.run(1000);
        bob.changePow(b, 20);
        assertTrue(b.powUnpublished());
        net.run(5 * DAY);
        assertEquals(16, b.powIn(Protocol.epoch(net.scheduler.now())), "nobody knows of it yet");
        bob.close();
        bob = net.reopen(tmp.resolve("bob"), 1);
        b = bob.identities().get(0);
        assertEquals(20, b.pow());
        assertTrue(b.powUnpublished());
        net.await(bob.maintain());
        assertFalse(b.powUnpublished());
        long day = Protocol.epoch(net.scheduler.now());
        assertEquals(16, b.powIn(day + 1));
        assertEquals(20, b.powIn(day + 2));
        assertEquals(16, bob.identities().get(0).powBefore());
        assertThrows(IllegalArgumentException.class, () -> bob.changePow(b, 21));
        assertThrows(IllegalArgumentException.class, () -> bob.changePow(b, 0));
    }

    /** The state of 0.4.0 had only the work asked for now. */
    @Test
    void theStateOf040IsRead() throws Exception {
        MailState s = new MailState();
        s.accounts.add(new MailState.Account(b));
        byte[] now = s.encode();
        int key = 4 + 1 + 2 + 2 + 3 + 2 + b.signingKey().encoded().length; // then an empty certificate, the seed, RPK
        int copied = key + 4 + 2 + 32 + 48;
        int at = copied + 8 + 2;
        assertEquals(16, now[at]);
        byte[] then = Bytes.concat(Arrays.copyOf(now, key), Arrays.copyOfRange(now, key + 6, copied),
                Arrays.copyOfRange(now, copied + 8, at + 1), Arrays.copyOfRange(now, at + 6, now.length));
        then[4] = 2;
        MailState read = MailState.decode(then, MailNet.R);
        assertFalse(read.converted);
        Identity r = read.accounts.get(0).identity;
        assertEquals(b.address(), r.address());
        assertEquals(16, r.pow());
        assertEquals(16, r.powIn(1));
        assertFalse(r.powUnpublished());
        assertEquals(b.published(), r.published());
        assertEquals(1, r.keys().size());
    }
}
