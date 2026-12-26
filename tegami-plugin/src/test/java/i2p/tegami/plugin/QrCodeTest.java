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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class QrCodeTest {
    /** The same, module by module, as ZXing makes (which reads the codes in the Android app). */
    @Test
    void isWhatOthersMake() {
        assertArrayEquals(new String[] {
            "111111101100101111111",
            "100000101000001000001",
            "101110101001001011101",
            "101110100111101011101",
            "101110101000101011101",
            "100000100001101000001",
            "111111101010101111111",
            "000000000001100000000",
            "100111111100110010111",
            "010000001110101011100",
            "111111110000011010111",
            "100100010001000000100",
            "010000101100001001001",
            "000000001001100001100",
            "111111101010111111000",
            "100000101101110111100",
            "101110101001101111011",
            "101110101101100001100",
            "101110100110001010111",
            "100000100000011101111",
            "111111101001000000000",
        }, QrCode.of("tegami"));
    }

    @Test
    void growsWithTheText() {
        assertEquals(37, QrCode.of("tg1ae5s4uzyipbzge4i5j5ifpaaczwvl33aq7zcazrswlux3teiqsqcup5eitaq@tegami").length);
        assertEquals(53, QrCode.of("x".repeat(180)).length);
        assertThrows(IllegalArgumentException.class, () -> QrCode.of("x".repeat(181)));
    }

    @Test
    void reedSolomon() {
        // the example of the standard: 01234567 in version 1-M
        byte[] data = java.util.HexFormat.of().parseHex("10200c566180ec11ec11ec11ec11ec11");
        assertEquals("a524d4c1ed36c7872c55", java.util.HexFormat.of().formatHex(QrCode.reedSolomon(data, 10)));
    }
}
