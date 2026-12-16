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

import i2p.tegami.crypto.Bytes;
import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.MalformedPacketException;

/**
 * {@code HOP_i}: what one relay learns from its block of a return path (spec 8.3).
 *
 * <pre>
 * FINAL u8 ‖ NLEN u16 ‖ NEXT ‖ K_i[32] ‖ DLY u32 ‖ padding     = 448 bytes
 * </pre>
 *
 * @param last         {@code FINAL}: if set, {@code next} is the owner of the path
 * @param next         where to send the {@code K} next
 * @param key          {@code K_i}: the one-time key for this hop's SymSeal layer
 * @param delaySeconds {@code DLY}
 */
public record ReturnHop(boolean last, I2PDestination next, byte[] key, long delaySeconds) {
    public static final int SIZE = 448;
    public static final int KEY_SIZE = 32;
    /** Room for {@code NEXT}: 448 − 1 − 2 − 32 − 4. */
    public static final int MAX_NEXT = SIZE - 1 - 2 - KEY_SIZE - 4; // 409

    public ReturnHop {
        if (key.length != KEY_SIZE) {
            throw new IllegalArgumentException("K_i must be 32 bytes");
        }
        if (delaySeconds < 0 || delaySeconds > 0xFFFF_FFFFL) {
            throw new IllegalArgumentException("DLY is u32");
        }
        key = key.clone();
    }

    @Override
    public byte[] key() {
        return key.clone();
    }

    /** Encodes and pads with zeros to 448 bytes. */
    public byte[] encode() {
        byte[] dest = next.encoded();
        ByteWriter w = new ByteWriter(SIZE).u8(last ? 1 : 0).var16(dest).bytes(key).u32(delaySeconds);
        return w.zeros(SIZE - w.size()).toByteArray();
    }

    public static ReturnHop decode(byte[] data) throws MalformedPacketException {
        if (data.length != SIZE) {
            throw new MalformedPacketException("HOP must be " + SIZE + " bytes");
        }
        ByteReader r = new ByteReader(data);
        int fin = r.u8("FINAL");
        if (fin > 1) {
            throw new MalformedPacketException("FINAL must be 0 or 1");
        }
        int nlen = r.length16("NLEN", Math.min(MAX_NEXT, I2PDestination.LENGTH));
        I2PDestination next = I2PDestination.parse(r.bytes(nlen, "NEXT"));
        byte[] k = r.bytes(KEY_SIZE, "K");
        long dly = r.u32("DLY");
        r.rest(); // padding: not checked
        try {
            return new ReturnHop(fin == 1, next, k, dly);
        } finally {
            Bytes.zeroize(k);
        }
    }
}
