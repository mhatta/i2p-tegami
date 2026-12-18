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


package i2p.tegami.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class JsonTest {
    @Test
    void roundTrip() throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("s", "a\"b\\c\n\u3042");
        m.put("n", 42L);
        m.put("d", 1.5);
        m.put("t", true);
        m.put("z", null);
        m.put("l", List.of(1L, "x", List.of()));
        String text = Json.write(m);
        assertEquals(m, Json.parse(text));
    }

    @Test
    void neverFormsHtml() {
        String t = Json.write(Map.of("x", "</script><b>&"));
        assertFalse(t.contains("<") || t.contains(">") || t.contains("&"), t);
    }

    @Test
    void parsesEscapesAndNumbers() throws Exception {
        assertEquals("\u00e9/\t", Json.parse("\"\\u00e9\\/\\t\""));
        assertEquals(-12L, Json.parse(" -12 "));
        assertEquals(1e3, Json.parse("1e3"));
        assertEquals(List.of(), Json.parse("[ ]"));
        assertEquals(Map.of(), Json.parse("{}"));
    }

    @Test
    void rejectsWhatIsNotJson() {
        for (String bad : new String[] {"", "{", "[1,]", "{\"a\":1,}", "01", "1.", "tru", "\"\u0001\"", "{a:1}",
            "[1] [2]", "\"\\x\"", "'a'", "NaN"}) {
            assertThrows(Json.ParseException.class, () -> Json.parse(bad), bad);
        }
    }

    @Test
    void depthIsBounded() {
        char[] open = new char[Json.MAX_DEPTH + 2];
        Arrays.fill(open, '[');
        char[] close = new char[open.length];
        Arrays.fill(close, ']');
        assertThrows(Json.ParseException.class, () -> Json.parse(new String(open) + new String(close)));
        char[] ok = new char[Json.MAX_DEPTH];
        Arrays.fill(ok, '[');
        char[] okc = new char[ok.length];
        Arrays.fill(okc, ']');
        assertTrue(assertDoesNotThrow(new String(ok) + new String(okc)));
    }

    private static boolean assertDoesNotThrow(String s) {
        try {
            Json.parse(s);
            return true;
        } catch (Json.ParseException e) {
            return false;
        }
    }
}
