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

package i2p.tegami.crypto.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.crypto.Aead;
import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.DecryptionException;
import i2p.tegami.crypto.Hkdf;

class StoreTest {
    private static final SecureRandom RANDOM = new SecureRandom();
    /** Cheap parameters so the tests run fast; the defaults are exercised once below. */
    private static final KdfParameters CHEAP = new KdfParameters(64, 1, 1, new byte[16]);

    @Test
    void fileFormatMatchesSpec() throws Exception {
        MasterKey mk = MasterKey.random(RANDOM);
        byte[] fsalt = new byte[32];
        RANDOM.nextBytes(fsalt);
        byte[] pt = Bytes.utf8("address book");
        byte[] file = StoreCipher.encryptDerand(mk, "contacts", fsalt, pt);

        byte[] ik = Hkdf.sha256(mk.bytes(), new byte[0], Bytes.ascii("tegami/store-index/v1"), 32);
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(ik, "HmacSHA256"));
        byte[] fname = mac.doFinal(Bytes.ascii("contacts"));
        assertEquals(Bytes.toHex(fname), StoreCipher.diskName(mk, "contacts"));
        byte[] aad = Bytes.concat(Bytes.ascii("TGef\u0002"), fname);
        byte[] name = new byte[128];
        name[0] = 8;
        System.arraycopy(Bytes.ascii("contacts"), 0, name, 1, 8);
        byte[] nk = Hkdf.sha256(mk.bytes(), fsalt, Bytes.ascii("tegami/store-name/v1"), 32);
        byte[] fk = Hkdf.sha256(mk.bytes(), fsalt, Bytes.ascii("tegami/store/v2"), 32);
        assertArrayEquals(Bytes.concat(Bytes.ascii("TGef\u0002"), fsalt, Aead.encrypt(nk, aad, name),
                Aead.encrypt(fk, aad, pt)), file);
        assertEquals(pt.length + StoreCipher.OVERHEAD, file.length);
        assertArrayEquals(pt, StoreCipher.decrypt(mk, "contacts", file));
        assertEquals("contacts", StoreCipher.name(mk, Bytes.toHex(fname), Bytes.slice(file, 0, StoreCipher.HEADER_SIZE)));
        assertTrue(StoreCipher.isEncrypted(file));
        assertFalse(StoreCipher.isV1(file));
    }

    @Test
    void aFileOpensOnlyInItsPlace() {
        MasterKey mk = MasterKey.random(RANDOM);
        byte[] file = StoreCipher.encrypt(mk, "mail/a", Bytes.utf8("x"), RANDOM);
        assertThrows(DecryptionException.class, () -> StoreCipher.decrypt(mk, "mail/b", file));
        assertThrows(DecryptionException.class, () -> StoreCipher.name(mk, StoreCipher.diskName(mk, "mail/b"), file));
        assertThrows(IllegalArgumentException.class, () -> StoreCipher.diskName(mk, "n".repeat(128)));
    }

    @Test
    void readsVersion1() throws Exception {
        MasterKey mk = MasterKey.random(RANDOM);
        byte[] fsalt = new byte[32];
        byte[] fk = Hkdf.sha256(mk.bytes(), fsalt, Bytes.ascii("tegami/store/v1"), 32);
        byte[] head = Bytes.ascii("TGef\u0001");
        byte[] v1 = Bytes.concat(head, fsalt, Aead.encrypt(fk, head, Bytes.utf8("old")));
        assertTrue(StoreCipher.isV1(v1));
        assertArrayEquals(Bytes.utf8("old"), StoreCipher.decryptV1(mk, v1));
        assertThrows(DecryptionException.class, () -> StoreCipher.decrypt(mk, "x", v1));
    }

    @Test
    void freshSaltPerWrite() throws Exception {
        MasterKey mk = MasterKey.random(RANDOM);
        byte[] a = StoreCipher.encrypt(mk, "f", Bytes.utf8("x"), RANDOM);
        byte[] b = StoreCipher.encrypt(mk, "f", Bytes.utf8("x"), RANDOM);
        assertNotEquals(Bytes.toHex(a), Bytes.toHex(b));
        assertArrayEquals(StoreCipher.decrypt(mk, "f", a), StoreCipher.decrypt(mk, "f", b));
    }

    @Test
    void detectsWrongKeyAndTampering() {
        MasterKey mk = MasterKey.random(RANDOM);
        byte[] file = StoreCipher.encrypt(mk, "f", Bytes.utf8("secret"), RANDOM);
        assertThrows(DecryptionException.class, () -> StoreCipher.decrypt(MasterKey.random(RANDOM), "f", file));
        for (int pos : new int[] {0, 4, 5, 36, StoreCipher.HEADER_SIZE, file.length - 1}) {
            byte[] bad = file.clone();
            bad[pos] ^= 1;
            assertThrows(DecryptionException.class, () -> StoreCipher.decrypt(mk, "f", bad), "pos " + pos);
        }
        assertThrows(DecryptionException.class, () -> StoreCipher.decrypt(mk, "f", Bytes.slice(file, 0, StoreCipher.OVERHEAD - 1)));
    }

    @Test
    void argon2idDefaultsDeriveStableKey() {
        byte[] salt = new byte[16];
        KdfParameters p = new KdfParameters(KdfParameters.DEFAULT_MEMORY_KIB, KdfParameters.DEFAULT_ITERATIONS,
                KdfParameters.DEFAULT_PARALLELISM, salt);
        byte[] a = MasterKey.derive(Bytes.utf8("password"), p).bytes();
        byte[] b = MasterKey.derive(Bytes.utf8("password"), p).bytes();
        byte[] c = MasterKey.derive(Bytes.utf8("passwore"), p).bytes();
        assertArrayEquals(a, b);
        assertFalse(java.util.Arrays.equals(a, c));
        assertEquals(32, a.length);
    }

    @Test
    void kdfParametersEncoding() throws Exception {
        KdfParameters p = KdfParameters.generateDefault(RANDOM);
        byte[] enc = p.encode();
        assertEquals(34, enc.length);
        assertEquals(p, KdfParameters.decode(enc));

        byte[] badMagic = enc.clone();
        badMagic[0] = 'X';
        assertThrows(IOException.class, () -> KdfParameters.decode(badMagic));
        byte[] hugeMemory = enc.clone();
        hugeMemory[6] = (byte) 0xFF; // m >= 4 GiB
        assertThrows(IOException.class, () -> KdfParameters.decode(hugeMemory));
        byte[] zeroPasses = enc.clone();
        java.util.Arrays.fill(zeroPasses, 10, 14, (byte) 0);
        assertThrows(IOException.class, () -> KdfParameters.decode(zeroPasses));
        assertThrows(IOException.class, () -> KdfParameters.decode(Bytes.slice(enc, 0, 33)));
    }

    @Test
    void passwordCacheDerivesAndPersistsParameters(@TempDir Path dir) throws Exception {
        File dp = dir.resolve("derivparams").toFile();
        Files.write(dp.toPath(), CHEAP.encode());
        PasswordCache cache = new PasswordCache(dp, Duration.ofMinutes(10));

        assertThrows(PasswordException.class, cache::getKey);
        cache.setPassword(Bytes.utf8("pw"));
        MasterKey k1 = cache.getKey();
        assertSame(k1, cache.getKey(), "derived once");
        assertArrayEquals(MasterKey.derive(Bytes.utf8("pw"), CHEAP).bytes(), k1.bytes());

        // A file written under this key opens after the cache is rebuilt with the same password.
        byte[] file = StoreCipher.encrypt(k1, "f", Bytes.utf8("data"), RANDOM);
        PasswordCache cache2 = new PasswordCache(dp, Duration.ofMinutes(10));
        cache2.setPassword(Bytes.utf8("pw"));
        assertArrayEquals(Bytes.utf8("data"), StoreCipher.decrypt(cache2.getKey(), "f", file));

        // A wrong password yields a key that cannot open it.
        cache2.setPassword(Bytes.utf8("wrong"));
        assertFalse(k1.isDestroyed(), "another cache's key is untouched");
        assertThrows(DecryptionException.class, () -> StoreCipher.decrypt(cache2.getKey(), "f", file));
    }

    @Test
    void passwordCacheCreatesDerivParamsWhenMissing(@TempDir Path dir) throws Exception {
        File dp = dir.resolve("sub/derivparams").toFile();
        PasswordCache cache = new PasswordCache(dp, Duration.ofMinutes(10));
        cache.setPassword(Bytes.utf8("pw"));
        // The file is written on first key derivation, with the default cost.
        assertFalse(dp.exists());
        cache.getKey();
        assertTrue(dp.exists());
        KdfParameters p = KdfParameters.decode(Files.readAllBytes(dp.toPath()));
        assertEquals(KdfParameters.DEFAULT_MEMORY_KIB, p.memoryKiB());
        assertEquals(KdfParameters.DEFAULT_ITERATIONS, p.iterations());
        assertEquals(KdfParameters.DEFAULT_PARALLELISM, p.parallelism());
    }

    @Test
    void passwordCacheExpiresAndNotifies(@TempDir Path dir) throws Exception {
        File dp = dir.resolve("derivparams").toFile();
        Files.write(dp.toPath(), CHEAP.encode());
        AtomicLong now = new AtomicLong(1_000_000);
        PasswordCache cache = new PasswordCache(dp, Duration.ofMinutes(5), RANDOM, now::get);
        AtomicInteger provided = new AtomicInteger();
        AtomicInteger cleared = new AtomicInteger();
        cache.addPasswordCacheListener(new PasswordCacheListener() {
            @Override
            public void passwordProvided() {
                provided.incrementAndGet();
            }

            @Override
            public void passwordCleared() {
                cleared.incrementAndGet();
            }
        });

        byte[] pw = Bytes.utf8("pw");
        cache.setPassword(pw);
        MasterKey key = cache.getKey();
        assertEquals(1, provided.get());

        now.addAndGet(Duration.ofMinutes(4).toMillis());
        cache.checkExpiry();
        assertTrue(cache.isPasswordInCache());
        cache.getPassword(); // use resets the timer

        now.addAndGet(Duration.ofMinutes(4).toMillis());
        cache.checkExpiry();
        assertTrue(cache.isPasswordInCache());

        now.addAndGet(Duration.ofMinutes(6).toMillis());
        cache.checkExpiry();
        assertFalse(cache.isPasswordInCache());
        assertEquals(1, cleared.get());
        assertTrue(key.isDestroyed(), "master key wiped");
        assertArrayEquals(new byte[2], pw, "password array wiped");
        assertThrows(PasswordException.class, cache::getKey);
    }
}
