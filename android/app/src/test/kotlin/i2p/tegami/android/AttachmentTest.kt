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

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What an attachment is taken for, and how it is handed to another app. Pictures need a device. */
class AttachmentTest {
    private fun text(data: ByteArray) = (Attachment.of("a", data) as Attachment.PlainText).text

    @Test
    fun textIsTextWhateverItsNameSays() {
        assertEquals("手紙\n\tend", text("\uFEFF手紙\n\tend".toByteArray()))
        assertEquals("<img src=x>", text("<img src=x>".toByteArray()))
        assertEquals("", text(ByteArray(0)))
    }

    @Test
    fun whatIsNotTextIsForAnotherApp() {
        for (data in listOf(
            "%PDF-1.7 all of it readable".toByteArray(),
            byteArrayOf('a'.code.toByte(), 0, 'b'.code.toByte()),
            "手紙".toByteArray(charset("Shift_JIS")),
            ByteArray(256 * 1024 + 1) { 'a'.code.toByte() },
        )) {
            assertTrue(Attachment.of("a.txt", data) is Attachment.Other)
        }
    }

    @Test
    fun largePicturesAreMadeSmaller() {
        assertEquals(1, Attachment.sample(3_000, 10))
        assertEquals(2, Attachment.sample(10, 3_001))
        assertEquals(4, Attachment.sample(12_000, 9_000))
    }

    @Test
    fun hugePicturesAreNotRead() {
        assertTrue(Attachment.fits(8_000, 8_000))
        assertFalse(Attachment.fits(16_383, 16_383))
        assertFalse(Attachment.fits(Int.MAX_VALUE, Int.MAX_VALUE))
        assertFalse(Attachment.fits(-1, -1))
    }

    @Test
    fun longTextComesInPieces() {
        for (text in listOf("", "a", "\n", "a\nb", "\n".repeat(300_000), "x".repeat(300_000), "x\uD83D\uDE00".repeat(50_000), "line\n".repeat(9_999))) {
            val blocks = LongText.blocks(text)
            assertTrue(blocks.all { it.length <= 2_000 && it.count { c -> c == '\n' } <= 40 })
            assertEquals(text.replace("\n", ""), blocks.joinToString("").replace("\n", ""))
            assertTrue(blocks.none { it.isNotEmpty() && (it.last().isHighSurrogate() || it.first().isLowSurrogate()) })
            val b = LongText.beginning(text)
            assertTrue(text.startsWith(b) && b.length <= 60_000 && b.count { it == '\n' } <= 1_500)
            assertTrue(b == text || b.length > 1_000)
        }
        assertEquals(listOf("a\nb"), LongText.blocks("a\nb"))
    }

    @Test
    fun anotherAppReadsAnyPart() {
        val data = ByteArray(10) { it.toByte() }
        val to = ByteArray(8)
        assertEquals(4, AttachmentProvider.piece(data, 6, 8, to))
        assertArrayEquals(byteArrayOf(6, 7, 8, 9, 0, 0, 0, 0), to)
        assertEquals(2, AttachmentProvider.piece(data, 0, 2, to))
        assertEquals(0, AttachmentProvider.piece(data, 10, 8, to))
        assertEquals(0, AttachmentProvider.piece(data, -1, 8, to))
        assertEquals(0, AttachmentProvider.piece(data, Long.MAX_VALUE, 8, to))
    }
}
