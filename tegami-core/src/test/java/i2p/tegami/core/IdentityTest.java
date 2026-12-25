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
        assertEquals(T0, b.from());
        assertEquals(T0 + 30 * DAY, b.until());
    }

    @Test
    void rotationAndErasure() throws Exception {
        Identity id = Identity.create("alice", 0, c, T0, R);
        Fragment f = new Fragment(Bytes32.random(R),
                Bytes32.random(R), 1, 2, null, 0, new byte[1]);
        EmailPacket first = EmailPacket.seal(f,
                id.newestKey().publicKey(), ProtocolParams.DEFAULT, R);
        assertFalse(id.rotate(c, T0 + 22 * DAY, R));
        assertTrue(id.rotate(c, T0 + 23 * DAY, R), "seven days before UNTIL");
        assertEquals(2, id.keys().size());
        assertEquals(T0 + 23 * DAY, id.newestKey().from());
        assertNotNull(id.open(first, ProtocolParams.DEFAULT), "the old key still opens mail");
        assertEquals(T0 + 23 * DAY, id.bundle(R).from(), "the bundle carries the new key");
        assertTrue(id.rotate(c, T0 + 46 * DAY, R));
        assertNotNull(id.open(first, ProtocolParams.DEFAULT));
        id.rotate(c, T0 + 130 * DAY, R);
        assertThrows(DecryptionException.class, () -> id.open(first, ProtocolParams.DEFAULT), "erased RETENTION after UNTIL");
        assertTrue(id.keys().size() >= 1);
    }
}
