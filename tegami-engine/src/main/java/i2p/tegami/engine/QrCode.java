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

package i2p.tegami.engine;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Makes the QR code of an address (ISO/IEC 18004), so that a phone can read it
 * from the screen. Only what that needs: bytes, error correction level M,
 * versions 1 to 9.
 */
final class QrCode {
    /** For each version: error correction bytes a block, blocks of the first kind, their data bytes, blocks one byte longer. */
    private static final int[][] BLOCKS = {
        {10, 1, 16, 0}, {16, 1, 28, 0}, {26, 1, 44, 0}, {18, 2, 32, 0}, {24, 2, 43, 0},
        {16, 4, 27, 0}, {18, 4, 31, 0}, {22, 2, 38, 2}, {22, 3, 36, 2},
    };
    /** Where the middles of the alignment patterns are. */
    private static final int[][] ALIGNMENT = {
        {}, {6, 18}, {6, 22}, {6, 26}, {6, 30}, {6, 34}, {6, 22, 38}, {6, 24, 42}, {6, 26, 46},
    };

    private final int size;
    private final boolean[][] dark;
    /** The modules that are not data: they are not masked. */
    private final boolean[][] fixed;

    private QrCode(int version) {
        size = 17 + 4 * version;
        dark = new boolean[size][size];
        fixed = new boolean[size][size];
    }

    /**
     * The code for {@code text}, one string a row, with 1 for a dark module;
     * without the light border of four modules it needs around it.
     */
    static String[] of(String text) {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        int version = 1;
        while (version <= BLOCKS.length && data.length + 2 > capacity(version)) {
            version++;
        }
        if (version > BLOCKS.length) {
            throw new IllegalArgumentException("too long for a QR code: " + data.length + " bytes");
        }
        byte[] codewords = codewords(data, version);
        QrCode best = null;
        int least = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            QrCode q = new QrCode(version);
            q.patterns(version);
            q.format(mask);
            q.place(codewords);
            q.mask(mask);
            int p = q.penalty();
            if (p < least) {
                least = p;
                best = q;
            }
        }
        String[] rows = new String[best.size];
        for (int y = 0; y < best.size; y++) {
            StringBuilder b = new StringBuilder();
            for (int x = 0; x < best.size; x++) {
                b.append(best.dark[y][x] ? '1' : '0');
            }
            rows[y] = b.toString();
        }
        return rows;
    }

    /** The data bytes of a version, with the 12 bits of mode and length and the 4 that end the data. */
    private static int capacity(int version) {
        int[] b = BLOCKS[version - 1];
        return b[1] * b[2] + b[3] * (b[2] + 1);
    }

    // ---- the bytes

    private static byte[] codewords(byte[] data, int version) {
        byte[] all = new byte[capacity(version)];
        // mode 0100 (bytes), the length in 8 bits, the data, 0000
        all[0] = (byte) (0x40 | data.length >> 4);
        all[1] = (byte) (data.length << 4);
        for (int i = 0; i < data.length; i++) {
            all[i + 1] |= (byte) ((data[i] & 0xFF) >> 4);
            all[i + 2] = (byte) (data[i] << 4);
        }
        for (int i = data.length + 2, k = 0; i < all.length; i++, k++) {
            all[i] = (byte) (k % 2 == 0 ? 0xEC : 0x11);
        }
        int[] b = BLOCKS[version - 1];
        int blocks = b[1] + b[3];
        byte[][] parts = new byte[blocks][];
        byte[][] checks = new byte[blocks][];
        for (int i = 0, at = 0; i < blocks; i++) {
            int n = b[2] + (i < b[1] ? 0 : 1);
            parts[i] = Arrays.copyOfRange(all, at, at + n);
            checks[i] = reedSolomon(parts[i], b[0]);
            at += n;
        }
        byte[] out = new byte[all.length + blocks * b[0]];
        int o = 0;
        for (int i = 0; i <= b[2]; i++) {
            for (byte[] p : parts) {
                if (i < p.length) {
                    out[o++] = p[i];
                }
            }
        }
        for (int i = 0; i < b[0]; i++) {
            for (byte[] c : checks) {
                out[o++] = c[i];
            }
        }
        return out;
    }

    /** The remainder of {@code data} by the product of (x - 2^i) for i below {@code n}, over GF(256). */
    static byte[] reedSolomon(byte[] data, int n) {
        int[] generator = new int[n]; // without the leading 1
        generator[n - 1] = 1;
        int root = 1;
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                generator[j] = multiply(generator[j], root) ^ (j + 1 < n ? generator[j + 1] : 0);
            }
            root = multiply(root, 2);
        }
        int[] rest = new int[n];
        for (byte d : data) {
            int factor = d & 0xFF ^ rest[0];
            System.arraycopy(rest, 1, rest, 0, n - 1);
            rest[n - 1] = 0;
            for (int j = 0; j < n; j++) {
                rest[j] ^= multiply(generator[j], factor);
            }
        }
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) rest[i];
        }
        return out;
    }

    private static int multiply(int a, int b) {
        int r = 0;
        for (int i = 7; i >= 0; i--) {
            r = r << 1 ^ (r >> 7) * 0x11D;
            r ^= (b >> i & 1) * a;
        }
        return r;
    }

    // ---- the picture

    private void set(int x, int y, boolean on) {
        dark[y][x] = on;
        fixed[y][x] = true;
    }

    private void patterns(int version) {
        for (int i = 0; i < size; i++) {
            set(6, i, i % 2 == 0);
            set(i, 6, i % 2 == 0);
        }
        finder(3, 3);
        finder(size - 4, 3);
        finder(3, size - 4);
        int[] at = ALIGNMENT[version - 1];
        for (int x : at) {
            for (int y : at) {
                boolean corner = x == 6 && (y == 6 || y == size - 7) || x == size - 7 && y == 6;
                if (!corner) {
                    for (int dy = -2; dy <= 2; dy++) {
                        for (int dx = -2; dx <= 2; dx++) {
                            set(x + dx, y + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
                        }
                    }
                }
            }
        }
        if (version >= 7) {
            int rest = version;
            for (int i = 0; i < 12; i++) {
                rest = rest << 1 ^ (rest >> 11) * 0x1F25;
            }
            int bits = version << 12 | rest;
            for (int i = 0; i < 18; i++) {
                boolean on = (bits >> i & 1) != 0;
                set(size - 11 + i % 3, i / 3, on);
                set(i / 3, size - 11 + i % 3, on);
            }
        }
    }

    /** A corner square with its light border, around its middle. */
    private void finder(int mx, int my) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int x = mx + dx;
                int y = my + dy;
                if (x >= 0 && x < size && y >= 0 && y < size) {
                    int ring = Math.max(Math.abs(dx), Math.abs(dy));
                    set(x, y, ring != 2 && ring != 4);
                }
            }
        }
    }

    /** The level (M is 00) and the mask, twice. */
    private void format(int mask) {
        int rest = mask;
        for (int i = 0; i < 10; i++) {
            rest = rest << 1 ^ (rest >> 9) * 0x537;
        }
        int bits = (mask << 10 | rest) ^ 0x5412;
        for (int i = 0; i < 15; i++) {
            boolean on = (bits >> i & 1) != 0;
            if (i < 6) {
                set(8, i, on);
            } else if (i < 8) {
                set(8, i + 1, on);
            } else if (i == 8) {
                set(7, 8, on);
            } else {
                set(14 - i, 8, on);
            }
            if (i < 8) {
                set(size - 1 - i, 8, on);
            } else {
                set(8, size - 15 + i, on);
            }
        }
        set(8, size - 8, true);
    }

    /** Puts the bits in columns of two, from the right, up and down in turn. */
    private void place(byte[] codewords) {
        int i = 0;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) {
                right = 5; // past the timing pattern
            }
            boolean up = (right + 1 & 2) == 0;
            for (int v = 0; v < size; v++) {
                int y = up ? size - 1 - v : v;
                for (int x = right; x > right - 2; x--) {
                    if (!fixed[y][x] && i < codewords.length * 8) {
                        dark[y][x] = (codewords[i / 8] >> 7 - i % 8 & 1) != 0;
                        i++;
                    }
                }
            }
        }
    }

    private void mask(int mask) {
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                boolean flip = switch (mask) {
                    case 0 -> (x + y) % 2 == 0;
                    case 1 -> y % 2 == 0;
                    case 2 -> x % 3 == 0;
                    case 3 -> (x + y) % 3 == 0;
                    case 4 -> (x / 3 + y / 2) % 2 == 0;
                    case 5 -> x * y % 2 + x * y % 3 == 0;
                    case 6 -> (x * y % 2 + x * y % 3) % 2 == 0;
                    default -> ((x + y) % 2 + x * y % 3) % 2 == 0;
                };
                dark[y][x] ^= flip && !fixed[y][x];
            }
        }
    }

    /** How hard the picture is to read: the mask with the least is taken. */
    private int penalty() {
        int p = 0;
        int on = 0;
        for (int a = 0; a < size; a++) {
            p += line(a, false) + line(a, true);
            for (int b = 0; b < size; b++) {
                on += dark[a][b] ? 1 : 0;
                if (a > 0 && b > 0 && dark[a][b] == dark[a - 1][b] && dark[a][b] == dark[a][b - 1]
                        && dark[a][b] == dark[a - 1][b - 1]) {
                    p += 3;
                }
            }
        }
        return p + Math.abs(on * 20 - size * size * 10) / (size * size) * 10;
    }

    private int line(int at, boolean column) {
        int p = 0;
        int run = 0;
        int last = 0; // the last 11 modules
        for (int i = 0; i < size; i++) {
            boolean d = column ? dark[i][at] : dark[at][i];
            run = i > 0 && d == (last & 1) > 0 ? run + 1 : 1;
            if (run == 5) {
                p += 3;
            } else if (run > 5) {
                p++;
            }
            last = (last << 1 | (d ? 1 : 0)) & 0x7FF;
            if (i >= 10 && (last == 0b10111010000 || last == 0b00001011101)) {
                p += 40; // looks like a corner square
            }
        }
        return p;
    }
}
