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

package i2p.tegami.protocol.relay;

import java.security.SecureRandom;
import java.util.Arrays;

import i2p.tegami.crypto.Bytes;
import i2p.tegami.protocol.MalformedPacketException;

/**
 * What a fetch node puts in the DATA of a {@code K} before the return relays
 * add their layers (spec 8.3): {@code STATUS u8 ‖ LEN u32 ‖ PAYLOAD ‖ random}
 * to {@link #SIZE} bytes, so that the size of a {@code K} tells nothing of
 * what was fetched. STATUS is 0 (found, the payload is the data packet) or 2
 * (no data). An Index page also carries where the next page starts.
 */
public final class ReturnData {
    /** Plain DATA, before the layers: room for an Email packet or a page of 100 Index entries. */
    public static final int SIZE = 9_216;
    public static final int FOUND = 0;
    public static final int NO_DATA = 2;

    private ReturnData() {
    }

    public static byte[] encode(int status, byte[] payload, SecureRandom random) {
        if (5 + payload.length > SIZE) {
            throw new IllegalArgumentException("payload too large for a K: " + payload.length);
        }
        byte[] out = new byte[SIZE];
        random.nextBytes(out);
        out[0] = (byte) status;
        int n = payload.length;
        out[1] = (byte) (n >>> 24);
        out[2] = (byte) (n >>> 16);
        out[3] = (byte) (n >>> 8);
        out[4] = (byte) n;
        System.arraycopy(payload, 0, out, 5, payload.length);
        return out;
    }

    /** {status, payload}. */
    public static Object[] decode(byte[] data) throws MalformedPacketException {
        if (data.length != SIZE) {
            throw new MalformedPacketException("DATA of a K must be " + SIZE + " bytes once opened");
        }
        long len = Bytes.readU32(data, 1);
        if (len > SIZE - 5) {
            throw new MalformedPacketException("LEN too large");
        }
        return new Object[] {data[0] & 0xFF, Arrays.copyOfRange(data, 5, 5 + (int) len)};
    }
}
