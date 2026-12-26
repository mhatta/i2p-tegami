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

/** Text from others can be of any length, and laying it all out at once can take the app down. */
object LongText {
    /** What a screen shows of a text among other things; the rest has a screen of its own. */
    private const val SHOWN_CHARS = 60_000
    private const val SHOWN_LINES = 1_500

    /** What a list shows as one item. */
    private const val BLOCK_CHARS = 2_000
    private const val BLOCK_LINES = 40

    /** The beginning of [text], or all of it. */
    fun beginning(text: String): String = text.substring(0, end(text, 0, SHOWN_CHARS, SHOWN_LINES))

    /** [text] in pieces for a list that lays out only what is on the screen. The line break between two is left out. */
    fun blocks(text: String): List<String> {
        val out = ArrayList<String>()
        var at = 0
        while (at < text.length) {
            val end = end(text, at, BLOCK_CHARS, BLOCK_LINES)
            out += text.substring(at, if (end < text.length && text[end - 1] == '\n') end - 1 else end)
            at = end
        }
        return out
    }

    /** Where to stop: after a line break if there is one within the limits, and never inside a pair of surrogates. */
    private fun end(text: String, from: Int, chars: Int, lines: Int): Int {
        var after = -1
        var seen = 0
        val most = minOf(text.length.toLong(), from.toLong() + chars).toInt()
        for (i in from until most) {
            if (text[i] == '\n') {
                after = i + 1
                if (++seen == lines) {
                    return after
                }
            }
        }
        return when {
            most == text.length -> most
            after > 0 -> after
            text[most - 1].isHighSurrogate() -> most - 1
            else -> most
        }
    }
}
