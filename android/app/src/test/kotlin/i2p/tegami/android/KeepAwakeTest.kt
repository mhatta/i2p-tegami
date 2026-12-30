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

package i2p.tegami.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeepAwakeTest {
    @Test
    fun onlyWhileSendingGetsOn() {
        val awake = KeepAwake()
        assertFalse(awake.extend(null))
        assertTrue("it begins", awake.extend(0))
        assertFalse("nothing got through", awake.extend(0))
        assertTrue(awake.extend(3))
        assertFalse(awake.extend(3))
        assertTrue("one mail is done, another goes on", awake.extend(1))
        assertFalse(awake.extend(null))
        assertTrue("the next mail", awake.extend(1))
    }
}
