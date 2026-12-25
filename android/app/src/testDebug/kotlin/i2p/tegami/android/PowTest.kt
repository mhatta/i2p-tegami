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

import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PowTest {
    @Test
    fun measuresAndReports() {
        assertTrue(PowActivity.rate(50_000_000) > 1000)
        val text = PowActivity.report(listOf(100_000.0, 200_000.0, 300_000.0))
        assertTrue(text, text.contains("100 / 200 / 300 kH/s\n12 bit: 0.020 s"))
        assertTrue(text, text.contains("16 fragments (12 + 16 bit): 5.571 s"))
        assertTrue(text, text.endsWith("3000 fragments (12 + 12 bit): 2.0 min"))
    }
}
