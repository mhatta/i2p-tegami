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
        byte[] onDisk = Files.readAllBytes(dir.resolve("mail/x"));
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

    @Test
    void stateRoundTrip() throws Exception {
        MailConfig c = MailConfig.DEFAULT;
        Identity id = Identity.create("alice", 9, c, 1_797_400_000_000L, R);
        id.rotate(c, 1_797_400_000_000L + 23 * 86_400_000L, R);
        MailState s = new MailState();
        MailState.Account a = new MailState.Account(id);
        Address bob = Address.of(CompositeSignature.generate(R).publicKey());
        Contact cb = a.contact(bob);
        cb.bundle = Identity.create("bob", 3, c, 1_797_400_000_000L, R).bundle(R);
        cb.bundleFetched = 5;
        cb.myPair = Bytes32.random(R);
        cb.myPairFrom = 20_800;
        cb.myPairGiven = 6;
        a.lastEpoch.put(id.ah(), 20_801L);
        a.handled.put(Bytes32.random(R), 7L);
        s.accounts.add(a);
        byte[] enc = s.encode();
        MailState back = MailState.decode(enc);
        assertArrayEquals(enc, back.encode());
        MailState.Account b = back.account(id.address());
        assertEquals("alice", b.identity.name());
        assertEquals(2, b.identity.keys().size());
        assertEquals(cb.myPair, b.contacts.get(bob).myPair);
        assertArrayEquals(cb.bundle.encode(), b.contacts.get(bob).bundle.encode());
    }
}
