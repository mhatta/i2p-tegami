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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.crypto.store.BackupException;
import i2p.tegami.crypto.store.KdfParameters;
import i2p.tegami.crypto.store.MasterKey;
import i2p.tegami.crypto.store.PasswordIncorrectException;
import i2p.tegami.crypto.store.StoreCipher;
import i2p.tegami.protocol.Bytes32;

/** Spec 10: everything on the device is encrypted. */
class LocalStoreTest {
    static final SecureRandom R = new SecureRandom();
    static final byte[] PW = "correct horse".getBytes(StandardCharsets.UTF_8);
    @TempDir
    Path dir;

    static KdfParameters cheap() {
        byte[] salt = new byte[KdfParameters.SALT_SIZE];
        R.nextBytes(salt);
        return new KdfParameters(8, 1, 1, salt);
    }

    @Test
    void filesAreEncryptedAndNeedThePassword() throws Exception {
        try (LocalStore s = LocalStore.create(dir, PW, cheap(), R)) {
            s.write("mail/x", "secret text".getBytes(StandardCharsets.UTF_8));
            assertArrayEquals("secret text".getBytes(StandardCharsets.UTF_8), s.read("mail/x"));
            assertEquals(List.of("mail/x"), s.list("mail"));
        }
        Path[] files;
        try (java.util.stream.Stream<Path> l = Files.list(dir.resolve(LocalStore.FILES))) {
            files = l.toArray(Path[]::new);
        }
        assertEquals(1, files.length);
        assertTrue(files[0].getFileName().toString().matches("[0-9a-f]{64}"), "the name says nothing");
        byte[] onDisk = Files.readAllBytes(files[0]);
        assertTrue(StoreCipher.isEncrypted(onDisk));
        assertFalse(new String(onDisk, StandardCharsets.ISO_8859_1).contains("secret"));
        assertThrows(PasswordIncorrectException.class,
                () -> LocalStore.open(dir, "wrong".getBytes(StandardCharsets.UTF_8), R));
        try (LocalStore s = LocalStore.open(dir, PW, R)) {
            assertArrayEquals("secret text".getBytes(StandardCharsets.UTF_8), s.read("mail/x"));
        }
        assertThrows(java.io.IOException.class, () -> LocalStore.create(dir, PW, cheap(), R), "no overwrite");
    }

    @Test
    void storeWithoutPassword() throws Exception {
        MasterKey mk = MasterKey.random(R);
        byte[] raw = mk.bytes().clone();
        try (LocalStore s = LocalStore.withKey(dir, mk, R)) {
            s.write("pending/a", new byte[] {1, 2, 3});
        }
        assertFalse(Files.exists(dir.resolve(LocalStore.DERIVPARAMS)));
        try (LocalStore s = LocalStore.withKey(dir, MasterKey.ofBytes(raw), R)) {
            assertArrayEquals(new byte[] {1, 2, 3}, s.read("pending/a"));
        }
    }

    /** A file of version 1, as 0.1.0 wrote it. */
    static byte[] v1(MasterKey mk, byte[] plain) {
        byte[] fsalt = new byte[32];
        R.nextBytes(fsalt);
        byte[] head = "TGef\u0001".getBytes(StandardCharsets.US_ASCII);
        byte[] fk = i2p.tegami.crypto.Hkdf.key(mk.bytes(), fsalt, "tegami/store/v1");
        return i2p.tegami.crypto.Bytes.concat(head, fsalt, i2p.tegami.crypto.Aead.encrypt(fk, head, plain));
    }

    @Test
    void aStoreOfVersion1IsConvertedWhenItIsOpened() throws Exception {
        KdfParameters p = cheap();
        MasterKey mk = MasterKey.derive(PW, p);
        String mail = "mail/" + "ab".repeat(8) + "_" + "cd".repeat(32);
        String imap = "imap_tg1" + "q".repeat(60);
        Files.write(dir.resolve("derivparams"), p.encode());
        Files.write(dir.resolve("apppasswords"), "[]".getBytes(StandardCharsets.UTF_8)); // not a store file
        for (String d : List.of("mail", "pending", "sent")) {
            Files.createDirectories(dir.resolve(d));
        }
        Files.write(dir.resolve("state"), v1(mk, new MailState().encode()));
        for (String n : List.of(mail, imap, "pending/p", "sent/s", "contacts")) {
            Files.write(dir.resolve(n), v1(mk, n.getBytes(StandardCharsets.UTF_8)));
        }
        Files.write(dir.resolve("pending/q.tmp"), new byte[] {1});
        java.nio.file.attribute.FileTime old = java.nio.file.attribute.FileTime.fromMillis(1_700_000_000_000L);
        Files.setLastModifiedTime(dir.resolve("pending/p"), old);

        assertThrows(PasswordIncorrectException.class,
                () -> LocalStore.open(dir, "wrong".getBytes(StandardCharsets.UTF_8), R));
        assertTrue(Files.exists(dir.resolve(mail)), "a wrong password converts nothing");

        // interrupted: a file already written anew, the old one not yet deleted
        Path first = dir.resolve(LocalStore.FILES).resolve(StoreCipher.diskName(mk, "contacts"));
        Files.createDirectories(first.getParent());
        Files.write(first, StoreCipher.encrypt(mk, "contacts", "contacts".getBytes(StandardCharsets.UTF_8), R));

        for (int i = 0; i < 2; i++) { // converted, and then as any store
            try (LocalStore s = LocalStore.open(dir, PW, R)) {
                for (String n : List.of(mail, imap, "pending/p", "sent/s", "contacts")) {
                    assertEquals(n, new String(s.read(n), StandardCharsets.UTF_8));
                }
                assertEquals(List.of(mail), s.list("mail"));
                assertEquals(List.of("pending/p"), s.list("pending"));
                assertEquals(old.toMillis(), s.modified("pending/p"));
                assertEquals(0, MailState.decode(s.read("state"), R).accounts.size());
            }
        }
        try (java.util.stream.Stream<Path> l = Files.walk(dir)) {
            List<String> left = l.filter(Files::isRegularFile).map(f -> dir.relativize(f).toString().replace('\\', '/'))
                    .filter(f -> !f.matches("files/[0-9a-f]{64}")).sorted().toList();
            assertEquals(List.of("apppasswords", "derivparams", "state"), left, "no old name is left");
        }
        assertFalse(Files.exists(dir.resolve("mail")));
    }

    @Test
    void filesPutInAnotherPlaceOrDamagedAreNotListed() throws Exception {
        try (LocalStore s = LocalStore.create(dir, PW, cheap(), R)) {
            s.write("mail/a", new byte[] {1});
            s.write("mail/b", new byte[] {2});
            s.write("mailbox", new byte[] {3});
        }
        try (LocalStore s = LocalStore.open(dir, PW, R)) {
            assertEquals(List.of("mail/a", "mail/b"), s.list("mail"));
            s.delete("mail/a");
            s.write("mail/c", new byte[] {4});
            assertEquals(List.of("mail/b", "mail/c"), s.list("mail"));
        }
        MasterKey mk = MasterKey.derive(PW, KdfParameters.decode(Files.readAllBytes(dir.resolve("derivparams"))));
        Path f = dir.resolve(LocalStore.FILES);
        Files.copy(f.resolve(StoreCipher.diskName(mk, "mail/b")), f.resolve(StoreCipher.diskName(mk, "mail/c")),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        try (LocalStore s = LocalStore.open(dir, PW, R)) {
            assertEquals(List.of("mail/b"), s.list("mail"));
            assertThrows(i2p.tegami.crypto.DecryptionException.class, () -> s.read("mail/c"));
        }
    }

    @Test
    void stateRoundTrip() throws Exception {
        MailConfig c = MailConfig.DEFAULT;
        Identity id = Identity.create("alice", 9, c, 1_797_400_000_000L, R);
        id.rotate(c, 1_797_400_000_000L + 23 * 86_400_000L, R);
        MailState s = new MailState();
        MailState.Account a = new MailState.Account(id);
        Address bob = Address.of(CompositeSignature.generate(R).publicKey(), new byte[32]);
        Contact cb = a.contact(bob);
        cb.bundle = Identity.create("bob", 3, c, 1_797_400_000_000L, R).bundle(R);
        cb.bundleFetched = 5;
        cb.myPair = Bytes32.random(R);
        cb.myPairFrom = 20_800;
        cb.myPairGiven = 6;
        cb.shown = Bytes32.random(R);
        cb.shownFor = 8;
        cb.retired.add(new Contact.Retired(Bytes32.random(R), 20_700, 9));
        a.lastEpoch.put(id.ah(), 20_801L);
        a.handled.put(Bytes32.random(R), 7L);
        s.accounts.add(a);
        byte[] enc = s.encode();
        MailState back = MailState.decode(enc, R);
        assertArrayEquals(enc, back.encode());
        MailState.Account b = back.account(id.address());
        assertEquals("alice", b.identity.name());
        assertEquals(2, b.identity.keys().size());
        assertEquals(cb.myPair, b.contacts.get(bob).myPair);
        assertEquals(cb.shown, b.contacts.get(bob).shown);
        assertEquals(cb.retired, b.contacts.get(bob).retired);
        assertArrayEquals(cb.bundle.encode(), b.contacts.get(bob).bundle.encode());
    }

    /** A state of 0.3.0: the identity keeps its keys and name, and gets a reserve key and a new address. */
    @Test
    void stateOfVersion1IsConverted() throws Exception {
        CompositeSignature.PrivateKey key = CompositeSignature.generate(R);
        String bob = Address.oldOf(CompositeSignature.generate(R).publicKey()).toString();
        byte[] seed = Bytes32.random(R).bytes();
        i2p.tegami.protocol.ByteWriter w = new i2p.tegami.protocol.ByteWriter().bytes(utf8("TGst")).u8(1).u16(1);
        w.var16(utf8("alice")).var16(key.encoded()).u8(9).u64(1234);
        w.u16(1).bytes(seed).u64(10).u64(20);
        w.u16(1).var16(utf8(bob)).var32(new byte[6600]).u64(5).u8(3);
        w.bytes32(Bytes32.random(R)).u32(20_800).u64(6).bytes32(Bytes32.random(R)).u32(20_800).u64(6);
        w.u16(1).bytes32(Bytes32.random(R)).u32(20_801);
        w.u32(1).bytes32(Bytes32.random(R)).u64(7);
        MailState s = MailState.decode(w.toByteArray(), R);
        assertTrue(s.converted);
        MailState.Account a = s.accounts.get(0);
        Identity id = a.identity;
        assertEquals("alice", id.name());
        assertEquals(9, id.pow());
        assertEquals(0, id.published(), "to be published at once");
        assertArrayEquals(seed, id.newestKey().seed());
        assertArrayEquals(key.encoded(), id.signingKey().encoded());
        assertEquals(Address.oldOf(key.publicKey()), id.oldAddress());
        assertEquals(Address.of(key.publicKey(), id.reserveKey().hash()), id.address());
        assertTrue(a.contacts.isEmpty() && a.lastEpoch.isEmpty() && a.handled.isEmpty());
        id.bundle(R).verifyFor(id.address());

        MailState again = MailState.decode(s.encode(), R);
        assertFalse(again.converted);
        assertEquals(id.address(), again.accounts.get(0).identity.address(), "the reserve key is kept");
        assertEquals(id.oldAddress(), again.accounts.get(0).identity.oldAddress());
        assertArrayEquals(s.encode(), again.encode());
    }

    /** Anyone can write under any number of addresses; the state must still fit its file (audit before 0.4.0). */
    @Test
    void strangersDoNotFillTheState() throws Exception {
        MailConfig c = MailConfig.DEFAULT;
        MailState.Account a = new MailState.Account(Identity.create("alice", 0, c, 1_797_400_000_000L, R));
        Address friend = Address.fromHash(Bytes32.random(R).bytes());
        a.contact(friend).myPair = Bytes32.random(R);
        Address first = null;
        for (int i = 0; i < MailState.MAX_CONTACTS + 500; i++) {
            Address x = Address.fromHash(Bytes32.random(R).bytes());
            first = first == null ? x : first;
            Contact s = a.contact(x);
            s.theirPair = Bytes32.random(R);
            s.theirPairReceived = i + 1;
        }
        assertEquals(MailState.MAX_CONTACTS, a.contacts.size());
        assertTrue(a.contacts.containsKey(friend), "whom the user has written to stays");
        assertFalse(a.contacts.containsKey(first));
        MailState s = new MailState();
        s.accounts.add(a);
        assertEquals(MailState.MAX_CONTACTS, MailState.decode(s.encode(), R).accounts.get(0).contacts.size());
    }

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void thePasswordCanBeChangedTakenAwayAndSetAgain() throws Exception {
        Path d = dir.resolve("mail");
        byte[] other = utf8("battery staple");
        java.nio.file.attribute.FileTime old = java.nio.file.attribute.FileTime.fromMillis(1_700_000_000_000L);
        MasterKey key = MasterKey.random(R);
        byte[] raw = key.bytes();
        try (LocalStore s = LocalStore.create(d, PW, cheap(), R)) {
            s.write("mail/x", utf8("one"));
            s.write("pending/p", utf8("two"));
            Files.setLastModifiedTime(d.resolve(LocalStore.FILES).resolve(
                    StoreCipher.diskName(MasterKey.ofBytes(s.masterKeyBytes()), "pending/p")), old);
            Files.write(d.resolve("apppasswords"), utf8("[]"));
            s.changePassword(other, cheap());
            // the same store object goes on
            assertArrayEquals(utf8("one"), s.read("mail/x"));
            assertEquals(old.toMillis(), s.modified("pending/p"));
            s.write("mail/y", utf8("three"));
            assertEquals(List.of("mail/x", "mail/y"), s.list("mail"));
        }
        assertFalse(Files.exists(d.resolve("apppasswords")), "it holds the old key");
        assertOnly(d);
        assertThrows(PasswordIncorrectException.class, () -> LocalStore.open(d, PW, R));
        try (LocalStore s = LocalStore.open(d, other, R)) {
            assertEquals(List.of("mail/x", "mail/y"), s.list("mail"));
            s.changeKey(key);
            assertArrayEquals(utf8("three"), s.read("mail/y"));
        }
        assertFalse(Files.exists(d.resolve(LocalStore.DERIVPARAMS)));
        try (LocalStore s = LocalStore.withKey(d, MasterKey.ofBytes(raw), R)) {
            assertArrayEquals(utf8("two"), s.read("pending/p"));
            s.changePassword(PW, cheap());
        }
        try (LocalStore s = LocalStore.open(d, PW, R)) {
            assertArrayEquals(utf8("two"), s.read("pending/p"));
        }
    }

    private static byte[] backup(LocalStore s, boolean moved) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (Backup.Writer w = new Backup.Writer(out, PW, cheap(), R, 1234, moved)) {
            s.backUp(w);
        }
        return out.toByteArray();
    }

    private static Backup.Reader read(byte[] backup) throws Exception {
        return new Backup.Reader(new java.io.ByteArrayInputStream(backup), PW);
    }

    @Test
    void aBackupBecomesAStoreWithAllThatWasInTheOther() throws Exception {
        java.nio.file.attribute.FileTime old = java.nio.file.attribute.FileTime.fromMillis(1_700_000_000_000L);
        byte[] large = new byte[300_000];
        R.nextBytes(large);
        byte[] raw;
        byte[] file;
        byte[] state;
        MasterKey key = MasterKey.random(R);
        try (LocalStore s = LocalStore.withKey(dir.resolve("a/mail"), key, R)) {
            s.write("mail/x", large);
            s.write("empty", new byte[0]);
            s.write("pending/p", utf8("手紙"));
            Files.setLastModifiedTime(dir.resolve("a/mail").resolve(LocalStore.FILES).resolve(
                    StoreCipher.diskName(MasterKey.ofBytes(s.masterKeyBytes()), "pending/p")), old);
            state = s.read("state");
            file = backup(s, true);
        }
        Path d = dir.resolve("b/mail");
        Files.createDirectories(d); // empty, as a stop at the wrong moment may leave it
        try (Backup.Reader r = read(file)) {
            assertEquals(1234, r.made());
            assertTrue(r.moved());
            LocalStore s = LocalStore.restore(d, r, PW, cheap(), R);
            assertFalse(Files.exists(d.resolve(LocalStore.STATE)), "not there yet");
            s.write("empty", utf8("no more"));
            s.install(d);
            assertOnly(d);
            s.write("new", new byte[] {1});
            s.close();
        }
        try (LocalStore s = LocalStore.open(d, PW, R)) {
            assertArrayEquals(large, s.read("mail/x"));
            assertArrayEquals(utf8("no more"), s.read("empty"));
            assertArrayEquals(utf8("手紙"), s.read("pending/p"));
            assertArrayEquals(state, s.read("state"));
            assertTrue(s.exists("new"));
            assertEquals(old.toMillis(), s.modified("pending/p"));
        }
        try (Backup.Reader r = read(file)) {
            LocalStore s = LocalStore.restore(d, r, PW, cheap(), R);
            assertThrows(java.io.IOException.class, () -> s.install(d), "a store is never replaced");
            s.discard();
            assertOnly(d);
        }
    }

    @Test
    void aBadBackupLeavesNothing() throws Exception {
        Path d = dir.resolve("b/mail");
        Files.createDirectories(d.getParent());
        byte[] state = new MailState().encode();
        byte[] newer = state.clone();
        newer[4]++;
        Backup.Entry good = new Backup.Entry("state", 5, state);
        Backup.Entry x = new Backup.Entry("mail/x", 5, new byte[] {1});
        Object[][] cases = {{List.of(), false}, {List.of(x), false}, {List.of(x, good), false}, {List.of(good, x, x), false},
            {List.of(good, good), false}, {List.of(new Backup.Entry("state", 5, new byte[5])), false},
            {List.of(new Backup.Entry("state", 5, newer)), true}};
        for (Object[] c : cases) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            try (Backup.Writer w = new Backup.Writer(out, PW, cheap(), R, 0, false)) {
                for (Object e : (List<?>) c[0]) {
                    Backup.Entry b = (Backup.Entry) e;
                    w.add(new Backup.Entry(b.name(), b.time(), b.data().clone()));
                }
            }
            try (Backup.Reader r = read(out.toByteArray())) {
                assertEquals(c[1], assertThrows(BackupException.class, () -> LocalStore.restore(d, r, PW, cheap(), R),
                        "" + c[0]).newer());
            }
            try (java.util.stream.Stream<Path> l = Files.list(d.getParent())) {
                assertEquals(List.of(), l.toList());
            }
        }
        // stopped before it was in its place: the next start removes it
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (Backup.Writer w = new Backup.Writer(out, PW, cheap(), R, 0, false)) {
            w.add(good);
        }
        LocalStore.restore(d, read(out.toByteArray()), PW, cheap(), R).close();
        LocalStore.recover(d);
        try (java.util.stream.Stream<Path> l = Files.list(d.getParent())) {
            assertEquals(List.of(), l.toList());
        }
    }

    /** Nothing but the store: no half-written or old one beside it. */
    private void assertOnly(Path d) throws Exception {
        try (java.util.stream.Stream<Path> l = Files.list(d.getParent())) {
            assertEquals(List.of(d), l.toList());
        }
    }

    private static void copy(Path from, Path to) throws Exception {
        try (java.util.stream.Stream<Path> l = Files.walk(from)) {
            for (Path p : l.toList()) {
                Files.copy(p, to.resolve(from.relativize(p).toString()));
            }
        }
    }

    @Test
    void aChangeOfThePasswordThatWasInterruptedLosesNothing() throws Exception {
        byte[] other = utf8("battery staple");
        Path before = dir.resolve("a/before");
        Path after = dir.resolve("a/after");
        try (LocalStore s = LocalStore.create(before, PW, cheap(), R)) {
            s.write("mail/x", utf8("one"));
            copy(before, after);
        }
        try (LocalStore s = LocalStore.open(after, PW, R)) {
            s.changePassword(other, cheap());
        }
        // which of mail, mail.new and mail.old there are when it stops, and the password then
        Object[][] cases = {
            {before, null, null, PW},
            {before, "half", null, PW},
            {before, after, null, PW},
            {null, after, before, other},
            {after, null, before, other},
            {null, null, before, PW},
        };
        int n = 0;
        for (Object[] c : cases) {
            Path d = Files.createDirectories(dir.resolve("case" + n++)).resolve("mail");
            String[] suffix = {"", ".new", ".old"};
            for (int i = 0; i < 3; i++) {
                Path to = d.resolveSibling("mail" + suffix[i]);
                if (c[i] instanceof Path from) {
                    copy(from, to);
                } else if (c[i] != null) {
                    Files.createDirectories(to.resolve(LocalStore.FILES));
                    Files.write(to.resolve(LocalStore.DERIVPARAMS), cheap().encode());
                }
            }
            LocalStore.recover(d);
            assertOnly(d);
            try (LocalStore s = LocalStore.open(d, (byte[]) c[3], R)) {
                assertArrayEquals(utf8("one"), s.read("mail/x"), "case " + (n - 1));
            }
        }
        LocalStore.recover(dir.resolve("nothing/mail")); // the first start
        assertFalse(Files.exists(dir.resolve("nothing")));
    }

    @Test
    void aChangeOfThePasswordThatFailsLeavesTheStoreAsItWas() throws Exception {
        Path d = dir.resolve("mail");
        try (LocalStore s = LocalStore.create(d, PW, cheap(), R)) {
            s.write("mail/x", utf8("one"));
            // a state that cannot be read
            Files.write(d.resolve("state"), new byte[] {1, 2, 3});
            assertThrows(java.io.IOException.class, () -> s.changePassword(utf8("battery staple"), cheap()));
            assertArrayEquals(utf8("one"), s.read("mail/x"));
            assertOnly(d);
        }
    }
}
