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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.crypto.ReserveCopy;
import i2p.tegami.crypto.ReserveKey;
import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.transport.sim.NetworkConditions;

/** Mail with somebody who has replaced their signing key, and the copy of the reserve key. */
class SuccessionMailTest {
    @TempDir
    Path tmp;
    MailNet net = new MailNet(NetworkConditions.PERFECT, 9, 8, MailConfig.DEFAULT);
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
        return ("From: x\r\nSubject: s\r\n\r\n" + body).getBytes(StandardCharsets.UTF_8);
    }

    /** The one new message of {@code by}. */
    ReceivedMessage next(MailClient by, Identity id) {
        List<ReceivedMessage> l = net.await(by.poll(id));
        assertEquals(1, l.size());
        return l.get(0);
    }

    /** Alice's store as a thief copied it. */
    MailClient thief() throws Exception {
        try (Stream<Path> fs = Files.walk(tmp.resolve("alice"))) {
            for (Path f : fs.toList()) {
                Files.copy(f, tmp.resolve("thief").resolve(tmp.resolve("alice").relativize(f)));
            }
        }
        return net.reopen(tmp.resolve("thief"), 3);
    }

    void replace() {
        String before = a.address().toString();
        CompositeSignature.PublicKey key = a.signingKey().publicKey();
        assertTrue(alice.replaceSigningKey(a, null));
        assertEquals(before, a.address().toString());
        assertNotEquals(key, a.signingKey().publicKey());
        net.await(alice.publishBundle(a));
        net.run(1000);
    }

    @Test
    void theAddressStaysAndTheThiefIsSeen() throws Exception {
        net.await(bob.send(b, a.address(), mail("before"), true));
        assertEquals(b.address(), next(alice, a).signer());
        MailClient thief = thief();
        Identity stolen = thief.identities().get(0);
        net.run(1000);
        replace();
        thief.changePow(stolen, 13); // a bundle with a later FROM
        assertTrue(net.failure(thief.publishBundle(stolen)) != null, "the storage nodes refuse it");

        // Bob has Alice's old bundle at hand; her mail tells him of the new key
        net.await(alice.send(a, b.address(), mail("with the new key"), true));
        ReceivedMessage m = next(bob, b);
        assertEquals(a.address(), m.signer());
        assertTrue(m.text().endsWith("with the new key"));
        assertNull(HeaderFilter.unproven(m.message()));
        assertTrue(bob.contact(b, a.address()).replacedKey());
        assertNull(bob.contact(b, a.address()).bundle, "of the key before");

        net.await(thief.send(stolen, b.address(), mail("send money"), true));
        ReceivedMessage f = next(bob, b);
        assertNull(f.signer());
        assertEquals(new HeaderFilter.Unproven(HeaderFilter.Why.OLD_KEY, a.address()), HeaderFilter.unproven(f.message()));
        assertFalse(f.text().contains("From:"));

        net.await(bob.send(b, a.address(), mail("answer"), true));
        assertTrue(bob.contact(b, a.address()).bundle.isReplaced());
        assertTrue(next(alice, a).text().endsWith("answer"));
        // and after a restart
        bob.close();
        MailClient again = net.reopen(tmp.resolve("bob"), 1);
        Identity b2 = again.identities().get(0);
        net.await(thief.send(stolen, b.address(), mail("really"), true));
        assertNull(next(again, b2).signer());
        alice.close();
        MailClient alice2 = net.reopen(tmp.resolve("alice"), 0);
        assertEquals(a.address(), alice2.identities().get(0).address());
        net.await(alice2.send(alice2.identities().get(0), b.address(), mail("from the reopened store"), true));
        assertEquals(a.address(), next(again, b2).signer());
    }

    /** Whoever writes first gets the certificate from the storage nodes, with the bundle. */
    @Test
    void writingToSomebodyWithAReplacedKey() throws Exception {
        replace();
        net.await(bob.send(b, a.address(), mail("hello"), true));
        assertTrue(next(alice, a).text().endsWith("hello"));
        assertTrue(bob.contact(b, a.address()).replacedKey());
        net.await(bob.send(null, a.address(), mail("anonymous"), false));
        assertTrue(next(alice, a).text().endsWith("anonymous"));

        // replaced once more: Bob's certificate is no longer the last one
        net.run(1000);
        replace();
        net.run(86_400_000L + 1);
        net.await(bob.send(b, a.address(), mail("again"), true));
        assertTrue(net.await(alice.poll(a)).get(0).text().endsWith("again"));
    }

    /** Nodes that hide the certificate, or answer with the old bundle, cannot make Bob write to the thief. */
    @Test
    void anOldBundleIsNotTakenAgain() throws Exception {
        KeyBundle old = a.bundle(MailNet.R);
        replace();
        net.await(alice.send(a, b.address(), mail("new key"), true));
        next(bob, b);
        bob.close();
        LocalStore s = LocalStore.open(tmp.resolve("bob"), MailNet.PASSWORD, MailNet.R);
        MailClient misled = new MailClient(new HostileNodesTest.Net(net.nodes.get(1)) {
            @Override
            public java.util.concurrent.CompletableFuture<java.util.Optional<KeyBundle>> retrieveBundle(Bytes32 k) {
                return java.util.concurrent.CompletableFuture.completedFuture(java.util.Optional.of(old));
            }
        }, net.scheduler, s, net.config, MailNet.P, MailNet.R);
        Throwable t = net.failure(misled.send(misled.identities().get(0), a.address(), mail("x"), true));
        assertTrue(t.getMessage().contains("was replaced"), "" + t);
    }

    /** Anybody can make a bundle that says the key was replaced. One relay that answers with it must not stop the mail. */
    @Test
    void aMadeUpBundleDoesNotStopTheMail() throws Exception {
        CompositeSignature.PrivateKey other = CompositeSignature.generate(MailNet.R);
        long now = net.scheduler.now();
        byte[] c = i2p.tegami.protocol.data.Succession.create(i2p.tegami.crypto.Address.keyHash(a.signingKey().publicKey()),
                a.reserveKey(), other.publicKey(), now, MailNet.R).encode();
        c[c.length - 5] ^= 1;
        KeyBundle made = KeyBundle.create(other, i2p.tegami.protocol.data.Succession.decode(c), b.newestKey().publicKey(),
                now, now + 86_400_000L, 0, MailNet.R);
        made.verifyFor(a.address()); // looks right by itself
        int[] asked = {0};
        MailClient carol = net.client(tmp.resolve("carol"), new HostileNodesTest.Net(net.nodes.get(2)) {
            @Override
            public java.util.concurrent.CompletableFuture<java.util.Optional<KeyBundle>> retrieveBundle(Bytes32 k) {
                return asked[0]++ == 0 ? java.util.concurrent.CompletableFuture.completedFuture(java.util.Optional.of(made))
                        : super.retrieveBundle(k);
            }
        });
        Identity id = carol.createIdentity("Carol");
        net.await(carol.send(id, a.address(), mail("hello"), true));
        assertTrue(next(alice, a).text().endsWith("hello"));
    }

    /** A certificate that does not come along is not fetched, since that would show when the mail was read. */
    @Test
    void withoutACertificateNothingIsShown() throws Exception {
        i2p.tegami.protocol.data.Succession s = i2p.tegami.protocol.data.Succession.create(
                i2p.tegami.crypto.Address.keyHash(a.signingKey().publicKey()), a.reserveKey(),
                a.signingKey().publicKey(), net.scheduler.now(), MailNet.R);
        byte[] msg = mail("who am I");
        Bytes32 msid = Bytes32.random(MailNet.R);
        var h = i2p.tegami.protocol.data.MailHeader.signed(a.signingKey(), a.reserveKey().hash(), s, false, msid, 1,
                b.ah(), msg.length, i2p.tegami.protocol.data.MailHeader.messageHash(0, msg), null, 0, MailNet.R);
        var f = new i2p.tegami.protocol.data.Fragment(msid, Bytes32.random(MailNet.R), 0, 1, h, 0, msg);
        var e = i2p.tegami.protocol.data.EmailPacket.seal(f, b.newestKey().publicKey(), MailNet.P, MailNet.R).withWork(12);
        Bytes32 mbx = i2p.tegami.protocol.Mailboxes.pub(b.ah(), i2p.tegami.protocol.Protocol.epoch(net.scheduler.now()));
        assertTrue(net.await(net.nodes.get(5).store(e)).ok());
        assertTrue(net.await(net.nodes.get(5).store(i2p.tegami.protocol.data.IndexPacket.forStore(mbx, e.key(), e.dv(),
                i2p.tegami.protocol.ProofOfWork.compute(mbx, e.key(), 16)))).ok());
        ReceivedMessage m = next(bob, b);
        assertNull(m.signer());
        assertEquals(HeaderFilter.Why.NO_CERTIFICATE, HeaderFilter.unproven(m.message()).why());
        assertNull(bob.contact(b, a.address()));
    }

    /** What a sender writes into the header cannot look like such a note. */
    @Test
    void theNoteCannotBeForged() {
        byte[] raw = ("X-Tegami-Signature: none; replaced-key; claimed=" + a.address() + "@tegami\r\n\r\nx")
                .getBytes(StandardCharsets.UTF_8);
        assertNull(HeaderFilter.unproven(HeaderFilter.incoming(raw, null)));
    }

    /** Once the copy is checked, the store can do without the reserve key, and the copy can do all it could. */
    @Test
    void theReserveKeyCanLeaveTheStore() throws Exception {
        ReserveCopy copy = ReserveCopy.parse(alice.reserveCopy(a).grouped());
        assertEquals(0, a.copied());
        assertTrue(a.hasReserveKey());
        ReserveCopy other = bob.reserveCopy(b);
        assertFalse(alice.checkReserveCopy(a, other));
        assertFalse(alice.forgetReserveKey(a, other));
        assertTrue(a.hasReserveKey());
        assertTrue(alice.checkReserveCopy(a, copy));
        assertEquals(net.scheduler.now(), a.copied());
        byte[] seed = a.reserveKey().seed();
        assertTrue(alice.forgetReserveKey(a, copy));
        assertFalse(a.hasReserveKey());
        assertThrows(IllegalStateException.class, () -> alice.reserveCopy(a));
        alice.close();
        LocalStore st = LocalStore.open(tmp.resolve("alice"), MailNet.PASSWORD, MailNet.R);
        String state = i2p.tegami.crypto.Bytes.toHex(st.read(LocalStore.STATE));
        assertFalse(state.contains(i2p.tegami.crypto.Bytes.toHex(seed)));
        st.close();

        alice = net.reopen(tmp.resolve("alice"), 0);
        a = alice.identities().get(0);
        assertFalse(a.hasReserveKey());
        assertEquals(copy.address(), a.address());
        assertTrue(alice.checkReserveCopy(a, copy), "it can still be checked");
        assertFalse(alice.checkReserveCopy(a, other));
        net.await(alice.publishBundle(a));
        assertThrows(IllegalStateException.class, () -> alice.replaceSigningKey(a, null));
        assertFalse(alice.replaceSigningKey(a, other));
        assertNull(a.succession());
        assertTrue(alice.replaceSigningKey(a, copy));
        net.await(alice.publishBundle(a));
        net.await(alice.send(a, b.address(), mail("still me"), true));
        assertEquals(copy.address(), next(bob, b).signer());
    }

    private boolean brought(Identity from, MailClient of, Address to) {
        Contact c = of.contact(from, to);
        return c == null || c.needsCertificate(from.succession().hash());
    }

    /** The certificate goes along until the recipient has answered, and again when they have other keys. */
    @Test
    void theCertificateGoesAlongUntilTheAnswer() throws Exception {
        net.await(bob.send(b, a.address(), mail("before"), true));
        next(alice, a);
        net.await(alice.send(a, b.address(), mail("I am here"), true));
        next(bob, b);
        net.await(bob.send(b, a.address(), mail("sealed to the key before"), true)); // Bob has the bundle at hand
        net.run(1000);
        replace();
        next(alice, a);
        assertTrue(brought(a, alice, b.address()), "that mail does not show that he knows");
        net.await(alice.send(a, b.address(), mail("replaced"), true));
        assertEquals(a.address(), next(bob, b).signer());
        assertTrue(brought(a, alice, b.address()));
        net.await(bob.send(b, a.address(), mail("I see"), true));
        next(alice, a);
        assertFalse(brought(a, alice, b.address()));
        net.await(alice.send(a, b.address(), mail("short again"), true));
        assertEquals(a.address(), next(bob, b).signer());
        alice.close();
        alice = net.reopen(tmp.resolve("alice"), 0);
        a = alice.identities().get(0);
        assertFalse(brought(a, alice, b.address()), "kept in the store");

        // Bob goes back to a backup: he has a new key, and may know nothing of it
        net.run(1000);
        bob.renewKey(b);
        net.await(bob.publishBundle(b));
        net.run(86_400_001L);
        net.await(alice.send(a, b.address(), mail("with it, the next day"), true));
        assertTrue(brought(a, alice, b.address()));
    }

    /** The private mailboxes a thief may know are given up, without losing what is on its way. */
    @Test
    void privateMailboxesAreMadeAnew() throws Exception {
        net.await(bob.send(b, a.address(), mail("1"), true));
        next(alice, a);
        net.await(alice.send(a, b.address(), mail("2"), true));
        next(bob, b);
        Bytes32 alices = alice.contact(a, b.address()).myPair;
        Bytes32 bobs = bob.contact(b, a.address()).myPair;
        assertEquals(alices, bob.contact(b, a.address()).theirPair);
        net.run(1000);
        replace();
        assertNull(alice.contact(a, b.address()).myPair);
        // Bob does not know yet, and writes to the mailbox before
        assertTrue(net.await(bob.send(b, a.address(), mail("3"), true)).privateMailbox());
        assertTrue(next(alice, a).text().endsWith("3"));

        net.await(alice.send(a, b.address(), mail("4"), true));
        next(bob, b);
        Contact his = bob.contact(b, a.address());
        assertNotEquals(alices, his.theirPair);
        assertEquals(alice.contact(a, b.address()).myPair, his.theirPair);
        assertNull(his.myPair, "Alice's store had it");
        assertEquals(1, his.retired.size());
        assertTrue(net.await(bob.send(b, a.address(), mail("5"), true)).privateMailbox());
        assertNotEquals(bobs, bob.contact(b, a.address()).myPair);
        assertTrue(next(alice, a).text().endsWith("5"));
        Contact hers = alice.contact(a, b.address());
        assertEquals(bob.contact(b, a.address()).myPair, hers.theirPair);
        assertTrue(hers.retired.get(0).until() <= net.scheduler.now() + Contact.RETIRED_REST_MILLIS);
        net.run(Contact.RETIRED_REST_MILLIS + 1);
        net.await(alice.poll(a));
        assertTrue(hers.retired.isEmpty());
    }

    /** Only the paper is left: the address goes on with new keys, and mail reaches it, and not what the old keys read. */
    @Test
    void anAddressComesBackFromTheCopyAlone() throws Exception {
        net.await(bob.send(b, a.address(), mail("1"), true));
        next(alice, a);
        net.await(alice.send(a, b.address(), mail("2"), true));
        next(bob, b);
        assertTrue(bob.contact(b, a.address()).usesPrivateMailbox(net.config, net.scheduler.now()));
        ReserveCopy copy = ReserveCopy.parse(alice.reserveCopy(a).toString());
        assertThrows(IllegalArgumentException.class, () -> alice.recoverIdentity("again", copy));
        net.run(1000);

        MailClient phone = net.client(tmp.resolve("phone"), 4);
        Identity again = phone.recoverIdentity("Alice", copy);
        assertEquals(a.address(), again.address());
        assertTrue(again.hasReserveKey());
        net.await(phone.publishBundle(again));
        // what Bob has at hand lasts a day; then he learns of the new key from the bundle, in the middle of sending
        net.run(86_400_001L);
        assertFalse(net.await(bob.send(b, a.address(), mail("are you there"), true)).privateMailbox(),
                "the new device does not know the private mailbox");
        ReceivedMessage m = next(phone, again);
        assertEquals(b.address(), m.signer());
        assertTrue(m.text().endsWith("are you there"));
        net.await(phone.send(again, b.address(), mail("yes"), true));
        assertEquals(a.address(), next(bob, b).signer());
        assertTrue(net.await(bob.send(b, a.address(), mail("good"), true)).privateMailbox());
        assertTrue(next(phone, again).text().endsWith("good"));

        // the old device finds out when it publishes, and can take the address back
        assertFalse(alice.replacedElsewhere(a));
        assertTrue(net.failure(alice.publishBundle(a)) != null);
        assertTrue(alice.replacedElsewhere(a));
        assertFalse(phone.replacedElsewhere(again));
        assertTrue(alice.replaceSigningKey(a, null));
        assertTrue(a.succession().since() > again.succession().since());
        assertFalse(alice.replacedElsewhere(a));
        net.await(alice.publishBundle(a));
        net.await(phone.publishBundle(again).handle((v, e) -> null));
        assertTrue(phone.replacedElsewhere(again));
    }

    /** The way back to a backup: the bundle in the network may be for a key that was made later, and is lost. */
    @Test
    void aKeyThatIsLostDoesNotStandInTheWay() throws Exception {
        MailClient restored = thief(); // a copy from before what follows
        Identity r = restored.identities().get(0);
        net.run(60_000);
        alice.changePow(a, 13);
        net.await(alice.publishBundle(a));
        KeyBundle lost = a.bundle(MailNet.R);
        alice.close();
        net.run(60_000);
        r.renewFrom(lost.from() - 1000, net.config, MailNet.R); // as if the clock of the one that is lost had been ahead
        net.await(restored.publishBundle(r));
        net.run(600_000);
        assertTrue(r.newestKey().from() > lost.from());
        assertTrue(r.published() > 0);
        net.await(bob.send(b, a.address(), mail("can you read this"), true));
        assertTrue(net.await(restored.poll(r)).stream().anyMatch(m -> m.text().endsWith("can you read this")));
    }

    /** An address that was deleted here, and got back, is not said to be replaced elsewhere. */
    @Test
    void nothingIsLeftOfADeletedAddress() throws Exception {
        ReserveCopy copy = alice.reserveCopy(a);
        net.run(1000);
        MailClient phone = net.client(tmp.resolve("phone"), 4);
        net.await(phone.publishBundle(phone.recoverIdentity("Alice", copy)));
        net.failure(alice.publishBundle(a));
        assertTrue(alice.replacedElsewhere(a));
        alice.deleteIdentity(a);
        net.run(1000);
        assertFalse(alice.replacedElsewhere(alice.recoverIdentity("Alice", copy)));
    }

    /** One who was given a mailbox by many certificates in a row does not make us read ever more. */
    @Test
    void retiredMailboxesAreFew() throws Exception {
        net.await(bob.send(b, a.address(), mail("1"), true));
        next(alice, a);
        for (int i = 0; i < 6; i++) {
            net.await(alice.send(a, b.address(), mail("x"), true));
            net.run(1000);
            assertTrue(alice.replaceSigningKey(a, null));
        }
        assertEquals(Contact.MAX_RETIRED, alice.contact(a, b.address()).retired.size());
    }

    /** A store of 0.5.x opens, with everything in it. */
    @Test
    void theStateOfTheVersionBeforeIsRead() throws Exception {
        net.await(bob.send(b, a.address(), mail("x"), true));
        next(alice, a);
        net.await(alice.send(a, b.address(), mail("y"), true));
        alice.close();
        LocalStore st = LocalStore.open(tmp.resolve("alice"), MailNet.PASSWORD, MailNet.R);
        byte[] now = st.read(LocalStore.STATE);
        ByteReader r = new ByteReader(now);
        ByteWriter w = new ByteWriter().bytes(r.bytes(4, "magic"));
        r.u8("version");
        w.u8(3).u16(r.u16("identities"));
        w.var16(r.bytes(r.length16("name", 99), "name")).var16(r.bytes(r.length16("key", 999), "key"));
        assertEquals(0, r.length32("certificate", 99_999));
        w.bytes(r.bytes(r.length16("seed", 32), "seed")).bytes(r.bytes(48, "RPK"));
        assertEquals(0, r.u64("copied"));
        // what follows is as in version 3, but for the number of mailboxes offered before, after each contact
        byte[] rest = r.rest();
        ByteReader q = new ByteReader(rest);
        q.bytes(q.length16("old address", 0xFF), "old address");
        q.bytes(1 + 1 + 4 + 8, "POW");
        q.bytes(q.u16("keys") * 48, "keys");
        assertEquals(1, q.u16("contacts"));
        q.bytes(q.length16("address", 0xFF), "address");
        q.bytes(q.length32("bundle", 99_999), "bundle");
        q.u64("fetched");
        assertEquals(3, q.u8("flags"));
        q.bytes(2 * 44, "pairs");
        assertEquals(0, q.u8("retired"));
        byte[] tail = q.rest();
        st.write(LocalStore.STATE, w.bytes(i2p.tegami.crypto.Bytes.slice(rest, 0, rest.length - tail.length - 1)).bytes(tail)
                .toByteArray());
        st.close();
        alice = net.reopen(tmp.resolve("alice"), 0);
        Identity x = alice.identities().get(0);
        assertEquals(a.address(), x.address());
        assertTrue(x.hasReserveKey());
        assertTrue(alice.contact(x, b.address()).usesPrivateMailbox(net.config, net.scheduler.now()));
        net.await(alice.send(x, b.address(), mail("z"), true));
        assertEquals(2, net.await(bob.poll(b)).size());
    }
}
