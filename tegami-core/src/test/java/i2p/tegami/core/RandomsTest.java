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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.SecureRandom;
import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

class RandomsTest {
    private static final SecureRandom R = new SecureRandom();

    @Test
    void everyNumberBetweenAndNoOther() {
        Set<Long> seen = new HashSet<>();
        for (int i = 0; i < 2000; i++) {
            seen.add(Randoms.between(R, -2, 3));
        }
        assertEquals(Set.of(-2L, -1L, 0L, 1L, 2L), seen);
        assertEquals(7, Randoms.between(R, 7, 8));
        assertThrows(IllegalArgumentException.class, () -> Randoms.between(R, 7, 7));
    }

    @Test
    void timesAreSpreadEvenly() {
        long day = 86_400_000;
        int early = 0;
        for (int i = 0; i < 10_000; i++) {
            long t = Randoms.between(R, 0, day);
            assertTrue(t >= 0 && t < day);
            early += t < day / 4 ? 1 : 0;
        }
        assertEquals(2500, early, 300); // 7 standard deviations
    }
}
