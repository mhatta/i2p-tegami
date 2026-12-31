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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import i2p.tegami.crypto.Base32;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.MalformedPacketException;

/**
 * The built-in nodes file (spec 6.4): one I2P destination per line in I2P's
 * Base64 (with {@code -} and {@code ~} for {@code +} and {@code /}); lines
 * starting with {@code #} are comments, blank lines are ignored. After the
 * destination, and a space, may come the hash of the node's ML-DSA key
 * ({@code NKH}, spec 4.2) in Base32.
 */
public final class BuiltinNodes {
    private BuiltinNodes() {
    }

    /** @param key {@code NKH}, or {@code null} if the line has none */
    public record Entry(I2PDestination destination, Bytes32 key) {
        /** The line for the file. */
        public String line() {
            return encode(destination) + (key == null ? "" : " " + Base32.encode(key.bytes()));
        }
    }

    /**
     * Reads the file.
     *
     * @throws IOException if reading fails or a line is not a valid
     *         destination (with the line number)
     */
    public static List<I2PDestination> read(Reader in) throws IOException {
        List<I2PDestination> out = new ArrayList<>();
        for (Entry e : entries(in)) {
            out.add(e.destination());
        }
        return out;
    }

    /** As {@link #read}, with the keys. A destination that is there twice counts once, with the key if one has it. */
    public static List<Entry> entries(Reader in) throws IOException {
        Map<I2PDestination, Bytes32> out = new LinkedHashMap<>();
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
                String[] parts = s.split("\\s+");
                if (parts.length > 2) {
                    throw new IllegalArgumentException("more than a destination and a key");
                }
                I2PDestination d = decode(parts[0]);
                Bytes32 key = parts.length == 1 ? null : Bytes32.of(Base32.decode(parts[1]));
                Bytes32 before = out.putIfAbsent(d, key);
                if (before != null && key != null && !before.equals(key)) {
                    throw new IllegalArgumentException("another key than before for the same destination");
                }
            } catch (IllegalArgumentException | MalformedPacketException e) {
                throw new IOException("built-in nodes, line " + n + ": " + e.getMessage(), e);
            }
        }
        List<Entry> all = new ArrayList<>();
        out.forEach((d, key) -> all.add(new Entry(d, key)));
        return all;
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
