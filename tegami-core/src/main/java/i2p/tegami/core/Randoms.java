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

import java.util.Random;

/** What {@link Random} on Android before 15 lacks: {@code nextLong} with bounds. */
public final class Randoms {
    private Randoms() {
    }

    /** At least {@code least}, and less than {@code most}; for times, which are far below 2<sup>53</sup>. */
    public static long between(Random random, long least, long most) {
        if (least >= most) {
            throw new IllegalArgumentException("nothing between " + least + " and " + most);
        }
        return least + (long) (random.nextDouble() * (most - least));
    }
}
