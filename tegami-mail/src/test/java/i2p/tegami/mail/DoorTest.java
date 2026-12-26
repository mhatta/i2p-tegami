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

package i2p.tegami.mail;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DoorTest {
    long now = 1_000;
    final Door door = new Door(() -> now);

    @Test
    void nobodyGetsInWithoutACode() {
        assertNull(door.enter(null));
        assertNull(door.enter(""));
        assertFalse(door.admits(null));
        assertFalse(door.admits(""));
        door.code();
        assertNull(door.enter("0".repeat(32)));
        assertNull(door.enter(null));
    }

    @Test
    void aCodeUsedTwiceShutsBothOut() {
        String code = door.code();
        String thief = door.enter(code);
        assertTrue(door.admits(thief));
        assertNull(door.enter(code), "the user's browser, too late");
        assertFalse(door.admits(thief));
        String token = door.enter(door.code());
        assertTrue(door.admits(token), "the next page works");
        assertNull(door.enter(code), "the old code is forgotten");
        assertTrue(door.admits(token));
    }

    @Test
    void onlyTheLastPageWorks() {
        String first = door.enter(door.code());
        String code = door.code();
        assertTrue(door.admits(first), "until the next one is open");
        String second = door.enter(code);
        assertFalse(door.admits(first));
        assertTrue(door.admits(second));
    }

    @Test
    void codesAgeButTokensDoNot() {
        String token = door.enter(door.code());
        String late = door.code();
        now += Door.CODE_MILLIS + 1;
        assertNull(door.enter(late));
        assertTrue(door.admits(token));
        String inTime = door.code();
        now += Door.CODE_MILLIS;
        assertNotNull(door.enter(inTime));
    }
}
