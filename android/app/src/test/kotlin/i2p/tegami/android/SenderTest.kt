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

import i2p.tegami.client.ContactEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SenderTest {
    private val contacts = listOf(ContactEntry("佐藤 恵", "tg1sato"), ContactEntry("Bob", "tg1bob"))

    @Test
    fun onlyTheSignatureSaysWhoItIs() {
        assertEquals(Sender.Known("Bob", "tg1bob"), Sender.of("Alice <x@y>", "tg1bob", contacts))
        assertEquals(Sender.Anonymous, Sender.of("Bob <tg1bob@tegami>", null, contacts))
        assertEquals(Sender.Unknown("tg1new", "Carol", false), Sender.of("Carol <tg1new@tegami>", "tg1new", contacts))
        assertEquals(Sender.Unknown("tg1new", null, false), Sender.of("tg1new@tegami", "tg1new", contacts))
        assertEquals(Sender.Unknown("tg1new", null, false), Sender.of(null, "tg1new", contacts))
    }

    @Test
    fun aStrangerWithTheNameOfAContactIsNoticed() {
        for (name in listOf("Bob", "bob", "ＢＯＢ", "B o b", "B\u200Bob", "\"Bob\"")) {
            val s = Sender.of("$name <tg1new@tegami>", "tg1new", contacts) as Sender.Unknown
            assertEquals(name, true, s.posesAs)
        }
        assertEquals(true, (Sender.of("佐藤　恵 <a@b>", "tg1new", contacts) as Sender.Unknown).posesAs)
        assertEquals(false, (Sender.of("Bobby <a@b>", "tg1new", contacts) as Sender.Unknown).posesAs)
    }

    @Test
    fun namesInTheFromHeader() {
        assertEquals("A \"B\" C", Sender.displayName("\"A \\\"B\\\" C\" <a@b>"))
        assertNull(Sender.displayName(" <a@b>"))
        assertNull(Sender.displayName("a@b"))
    }

    @Test
    fun shortAddresses() {
        assertEquals("tg1abcd…wxyz", shortAddress("tg1abcdefghijklmnopqrstuvwxyz"))
    }
}
