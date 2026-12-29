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

package i2p.tegami.protocol.comm;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.Succession;

/** Shared checks for request fields. */
final class Requests {
    private Requests() {
    }

    /** {@code DTYP} of {@code Q} and {@code G}: {@code E}, {@code I}, {@code B} or {@code C}. */
    static boolean isRetrievableType(byte t) {
        return t == DataPacket.TYPE_EMAIL || t == DataPacket.TYPE_INDEX || t == DataPacket.TYPE_BUNDLE
                || t == DataPacket.TYPE_SUCCESSION;
    }

    static void checkRetrievableType(byte t) {
        if (!isRetrievableType(t)) {
            throw new IllegalArgumentException("DTYP must be E, I, B or C");
        }
    }

    static byte readRetrievableType(int t) throws MalformedPacketException {
        if (!isRetrievableType((byte) t) || t > 0x7F) {
            throw new MalformedPacketException("DTYP must be E, I, B or C, got 0x" + Integer.toHexString(t));
        }
        return (byte) t;
    }

    /** Whether MINPOW, BTIME and BKEY follow: for an Index, and for a C, where they say which part of which one. */
    static boolean hasCursor(byte t) {
        return t == DataPacket.TYPE_INDEX || t == DataPacket.TYPE_SUCCESSION;
    }

    /** For a C, MINPOW is the number of the part, BTIME 0 and BKEY its {@code HC}. */
    static boolean cursorFits(byte t, int minPow, long time, Bytes32 key) {
        return switch (t) {
            case DataPacket.TYPE_INDEX -> true;
            case DataPacket.TYPE_SUCCESSION -> minPow >= 0 && minPow < Succession.PARTS && time == 0;
            default -> minPow == 0 && time == 0 && key.equals(Bytes32.ZERO);
        };
    }
}
