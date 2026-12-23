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

package i2p.tegami.mailserver;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** An IMAP response being written: atoms, strings, literals and lists, spaced as the grammar wants. */
final class Out {
    private final ByteArrayOutputStream b = new ByteArrayOutputStream();
    private boolean space;

    Out raw(String s) {
        sep();
        b.writeBytes(s.getBytes(StandardCharsets.UTF_8));
        space = true;
        return this;
    }

    Out open() {
        sep();
        b.write('(');
        space = false;
        return this;
    }

    Out close() {
        b.write(')');
        space = true;
        return this;
    }

    Out nil() {
        return raw("NIL");
    }

    Out number(long n) {
        return raw(Long.toString(n));
    }

    Out nstring(String s) {
        return s == null ? nil() : string(s);
    }

    /** A quoted string where it can be one, else a literal. */
    Out string(String s) {
        boolean quotable = true;
        for (int i = 0; i < s.length() && quotable; i++) {
            char c = s.charAt(i);
            quotable = c >= 0x20 && c < 0x7F;
        }
        if (!quotable || s.length() > 1000) {
            return literal(s.getBytes(StandardCharsets.UTF_8));
        }
        sep();
        b.write('"');
        b.writeBytes(s.replace("\\", "\\\\").replace("\"", "\\\"").getBytes(StandardCharsets.US_ASCII));
        b.write('"');
        space = true;
        return this;
    }

    Out literal(byte[] data) {
        sep();
        b.writeBytes(("{" + data.length + "}\r\n").getBytes(StandardCharsets.US_ASCII));
        b.writeBytes(data);
        space = true;
        return this;
    }

    private void sep() {
        if (space) {
            b.write(' ');
        }
    }

    byte[] bytes() {
        return b.toByteArray();
    }
}
