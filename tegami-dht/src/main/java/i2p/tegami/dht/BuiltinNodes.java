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

package i2p.tegami.dht;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.MalformedPacketException;

/**
 * The built-in nodes file (spec 6.4): one I2P destination per line in I2P's
 * Base64 (with {@code -} and {@code ~} for {@code +} and {@code /}); lines
 * starting with {@code #} are comments, blank lines are ignored.
 */
public final class BuiltinNodes {
    private BuiltinNodes() {
    }

    /**
     * Reads the file.
     *
     * @throws IOException if reading fails or a line is not a valid
     *         destination (with the line number)
     */
    public static List<I2PDestination> read(Reader in) throws IOException {
        List<I2PDestination> out = new ArrayList<>();
        BufferedReader r = new BufferedReader(in);
        String line;
        int n = 0;
        while ((line = r.readLine()) != null) {
            n++;
            String s = line.strip();
            if (s.isEmpty() || s.startsWith("#")) {
                continue;
            }
            try {
                I2PDestination d = decode(s);
                if (!out.contains(d)) {
                    out.add(d);
                }
            } catch (IllegalArgumentException | MalformedPacketException e) {
                throw new IOException("built-in nodes, line " + n + ": " + e.getMessage(), e);
            }
        }
        return out;
    }

    /** Decodes one destination in I2P's Base64. */
    public static I2PDestination decode(String base64) throws MalformedPacketException {
        String std = base64.replace('-', '+').replace('~', '/');
        return I2PDestination.parse(Base64.getDecoder().decode(std));
    }

    /** Encodes a destination in I2P's Base64, as used in the file. */
    public static String encode(I2PDestination d) {
        return Base64.getEncoder().encodeToString(d.encoded()).replace('+', '-').replace('/', '~');
    }
}
