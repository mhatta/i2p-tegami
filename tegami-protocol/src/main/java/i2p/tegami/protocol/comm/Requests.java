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

import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.data.DataPacket;

/** Shared checks for request fields. */
final class Requests {
    private Requests() {
    }

    /** {@code DTYP} of {@code Q} and {@code G}: {@code E}, {@code I} or {@code B}. */
    static boolean isRetrievableType(byte t) {
        return t == DataPacket.TYPE_EMAIL || t == DataPacket.TYPE_INDEX || t == DataPacket.TYPE_BUNDLE;
    }

    static void checkRetrievableType(byte t) {
        if (!isRetrievableType(t)) {
            throw new IllegalArgumentException("DTYP must be E, I or B");
        }
    }

    static byte readRetrievableType(int t) throws MalformedPacketException {
        if (!isRetrievableType((byte) t) || t > 0x7F) {
            throw new MalformedPacketException("DTYP must be E, I or B, got 0x" + Integer.toHexString(t));
        }
        return (byte) t;
    }
}
