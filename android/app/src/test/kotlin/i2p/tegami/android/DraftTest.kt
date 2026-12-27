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

import i2p.tegami.client.SentMail.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DraftTest {
    private val a = "tg1" + "a".repeat(60)
    private val b = "tg1" + "b".repeat(60)

    @Test
    fun addressesAreAddedOnce() {
        var d = Draft("me")
        assertFalse(d.hasRecipient)
        d = d.plus(Kind.CC, a).plus(Kind.CC, b).plus(Kind.CC, a)
        assertEquals("$a@tegami,$b@tegami", d.cc)
        assertEquals(listOf("$a@tegami", "$b@tegami"), d.addresses(Kind.CC))
        assertEquals("", d.to)
        assertTrue(d.hasRecipient)
        assertFalse(d.isBlank)
        assertEquals("$a@tegami", d.copy(to = "$a@tegami,").addresses(Kind.TO).single())
        assertTrue(d.copy(cc = " , ").isBlank)
    }

    @Test
    fun allOfItIsKept() {
        val d = Draft("me", a, "subject", "text", signed = false, cc = b, bcc = "$a,$b", answers = "me" to "00ff")
        assertEquals(d, Draft.of(d.toDocument()))
        assertEquals(Draft("me"), Draft.of(Draft("me").toDocument()))
        assertEquals(a, Draft.of(mapOf("from" to "me", "to" to a))!!.to) // as 0.3 wrote it
    }
}
