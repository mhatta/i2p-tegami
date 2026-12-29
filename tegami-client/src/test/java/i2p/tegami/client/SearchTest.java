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

package i2p.tegami.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

class SearchTest {
    private static boolean found(String words, String text) {
        return new Search(words).look().in(text).found();
    }

    @Test
    void wordsAreFoundWhereverTheyAre() {
        String filler = "いろは ".repeat(20_000);
        for (int at = Search.PIECE - 12; at <= Search.PIECE + 2; at++) {
            String text = filler.substring(0, at) + "Ｔｅｇａｍｉの手紙" + filler;
            assertTrue(found("tegamiの手紙", text), "at " + at);
            assertTrue(found("手紙 いろは", text), "at " + at);
            assertFalse(found("tegamiの葉書", text), "at " + at);
        }
        assertTrue(found("end", filler + "end"));
        assertTrue(found("が", "x".repeat(Search.PIECE - 1) + "か\u3099"), "a character in two parts");
        assertFalse(found("x", ""));
        assertTrue(found("", ""));
    }

    /** One of these characters becomes 18: 4 KB on the wire are 4 MB of text, and were 50 MB in memory, several times. */
    @Test
    void aTextThatGrowsDoesNotFillTheMemory() {
        String text = "\uFDFA".repeat(1_400_000);
        int[] longest = new int[1];
        Search.pieces(text, p -> longest[0] = Math.max(longest[0], Search.plain(p).length()));
        assertTrue(longest[0] < 1_000_000, "at once: " + longest[0]);
        assertFalse(found("hello", text));
    }

    /** The name on the screen must end as the file does, or one would be saved that is not what it looks like. */
    @Test
    void namesOfAttachmentsDoNotRunBackwards() {
        Mime.Parsed p = Mime.parse(("Content-Type: application/octet-stream\r\n"
                + "Content-Disposition: attachment; filename=\"=?UTF-8?Q?photo=E2=80=AEgnp.html?=\"\r\n\r\nx")
                .getBytes(StandardCharsets.UTF_8));
        assertEquals(List.of("photo_gnp.html"), p.attachments().stream().map(Mime.AttachmentInfo::name).toList());
    }
}
