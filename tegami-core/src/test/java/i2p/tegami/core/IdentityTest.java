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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.SecureRandom;

import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.DecryptionException;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.Fragment;
import i2p.tegami.protocol.data.KeyBundle;

/** Spec 4.1, 4.3: encryption keys are rotated and erased. */
class IdentityTest {
    static final SecureRandom R = new SecureRandom();
    static final long T0 = 1_797_400_000_000L;
    static final long DAY = 86_400_000L;
    final MailConfig c = MailConfig.DEFAULT;

    @Test
    void bundleIsValidForTheAddress() throws Exception {
        Identity id = Identity.create("alice", 12, c, T0, R);
        KeyBundle b = id.bundle(R);
        b.verifyFor(id.address());
        assertEquals(12, b.pow());
        assertTrue(b.from() <= T0 && b.from() > T0 - DAY, "senders whose clock is slow can use it at once");
        assertEquals(b.from() + 30 * DAY, b.until());
    }

    /**
     * Everybody can read the key bundles. The addresses of one program are looked after at the same moment, and it must not
     * stand in their bundles: until 0.5.3 the same FROM, to the millisecond, showed that they belong together.
     */
    @Test
    void addressesOfOneProgramHaveNoTimesInCommon() {
        Identity a = Identity.create("work", 0, c, T0, R);
        Identity b = Identity.create("private", 0, c, T0, R);
        assertTrue(Math.abs(a.newestKey().from() - b.newestKey().from()) > 1000);
        java.util.Set<Long> gaps = new java.util.HashSet<>();
        for (long day = 1; day < 200; day++) { // opened once a day
            boolean x = a.rotate(c, T0 + day * DAY, R);
            boolean y = b.rotate(c, T0 + day * DAY, R);
            for (Identity i : new Identity[] {a, b}) {
                Identity.KemKey k = i.newestKey();
                assertTrue(k.from() <= T0 + day * DAY && k.until() >= T0 + day * DAY + 7 * DAY - DAY, "valid now, and for a while");
            }
            if (x || y) {
                gaps.add(Math.abs(a.newestKey().from() - b.newestKey().from()));
            }
        }
        assertTrue(gaps.size() > 5 && !gaps.contains(0L), "" + gaps);

        // away for months, and from a backup
        assertTrue(a.rotate(c, T0 + 400 * DAY, R) & b.rotate(c, T0 + 400 * DAY, R));
        assertTrue(Math.abs(a.newestKey().from() - b.newestKey().from()) > 1000);
        assertTrue(a.newestKey().until() > T0 + 428 * DAY);
        a.renew(c, T0 + 401 * DAY, R);
        b.renew(c, T0 + 401 * DAY, R);
        assertTrue(Math.abs(a.newestKey().from() - b.newestKey().from()) > 1000);
        assertTrue(a.newestKey().from() <= T0 + 401 * DAY);
    }

    @Test
    void aKeyThatWasReplacedMeanwhileDoesNotCountAsPublished() {
        Identity id = Identity.create("alice", 0, c, T0, R);
        KeyBundle b = id.bundle(R);
        id.renew(c, T0 + DAY, R);
        id.published(b, T0 + DAY);
        assertEquals(0, id.published());
        id.published(id.bundle(R), T0 + DAY);
        assertEquals(T0 + DAY, id.published());
    }

    @Test
    void rotationAndErasure() throws Exception {
        Identity id = Identity.create("alice", 0, c, T0, R);
        Fragment f = new Fragment(Bytes32.random(R),
                Bytes32.random(R), 1, 2, null, 0, new byte[1]);
        EmailPacket first = EmailPacket.seal(f,
                id.newestKey().publicKey(), ProtocolParams.DEFAULT, R);
        long end = id.newestKey().until();
        long due = Identity.nextDue(id.newestKey(), c);
        assertTrue(due <= end - 7 * DAY && due >= end - 7 * DAY * 3 / 2, "seven days before UNTIL, or up to half as long again");
        assertFalse(id.rotate(c, due - 1, R));
        assertTrue(id.rotate(c, due + 3_600_000, R));
        assertEquals(2, id.keys().size());
        assertEquals(due, id.newestKey().from(), "not when the program came to it");
        assertNotNull(id.open(first, ProtocolParams.DEFAULT), "the old key still opens mail");
        assertEquals(due, id.bundle(R).from(), "the bundle carries the new key");
        assertTrue(id.rotate(c, T0 + 46 * DAY, R));
        assertNotNull(id.open(first, ProtocolParams.DEFAULT));
        id.rotate(c, T0 + 130 * DAY, R);
        assertThrows(DecryptionException.class, () -> id.open(first, ProtocolParams.DEFAULT), "erased RETENTION after UNTIL");
        assertTrue(id.keys().size() >= 1);
    }
}
