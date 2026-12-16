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

package i2p.tegami.testvectors;

import static i2p.tegami.crypto.Bytes.toHex;

import i2p.tegami.crypto.Hashes;

/** A small Markdown writer for the human-readable vector summaries. */
final class Markdown {
    private final StringBuilder sb = new StringBuilder();

    Markdown append(Object text) {
        sb.append(text);
        return this;
    }

    void section(String title, String text) {
        sb.append("\n## ").append(title).append("\n\n").append(text).append('\n');
    }

    void table(String... headers) {
        if (sb.charAt(sb.length() - 2) != '\n') {
            sb.append('\n');
        }
        row(headers);
        StringBuilder sep = new StringBuilder("|");
        for (int i = 0; i < headers.length; i++) {
            sep.append(" --- |");
        }
        sb.append(sep).append('\n');
    }

    void row(String... cells) {
        sb.append('|');
        for (String c : cells) {
            sb.append(' ').append(c).append(" |");
        }
        sb.append('\n');
    }

    static String code(byte[] b) {
        return "`" + toHex(b) + "`";
    }

    static String digest(byte[] b) {
        return "SHA-256 `" + toHex(Hashes.sha256(b)) + "`";
    }

    @Override
    public String toString() {
        return sb.toString();
    }
}
