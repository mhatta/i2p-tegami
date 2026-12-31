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

class NewMailTest {
    private val mail = NewMail()

    @Test
    fun whatCameBetweenTwoChecksIsToldOf() {
        assertFalse("there when the process started", mail.came(3, false))
        assertFalse("nothing came", mail.came(3, false))
        assertTrue("the rest of a long mail, say, after the check", mail.came(4, false))
        assertFalse("once", mail.came(4, false))
    }

    @Test
    fun notWhatTheUserSees() {
        assertFalse(mail.came(0, true))
        assertFalse(mail.came(2, true))
        assertFalse("they left it unread", mail.came(2, false))
        assertFalse("they read one", mail.came(1, false))
        assertTrue(mail.came(2, false))
    }
}
