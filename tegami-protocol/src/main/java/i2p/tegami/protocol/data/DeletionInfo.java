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

package i2p.tegami.protocol.data;

import java.util.List;

import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.Protocol;

/**
 * Deletion information {@code T} (spec 7.4): the answer to a deletion query.
 *
 * <pre>
 * TYPE 'T' ‖ VER ‖ NP u16 ‖ NP × (KEY[32] ‖ DA[32] ‖ TIME u64)
 * </pre>
 */
public record DeletionInfo(List<Entry> entries) implements DataPacket {
    public static final int HEADER_SIZE = 1 + 1 + 2;
    public static final int ENTRY_SIZE = 32 + 32 + 8; // 72

    /**
     * @param key  the deleted {@code KEY}
     * @param da   the {@code DA} that authorised it
     * @param time deletion time
     */
    public record Entry(Bytes32 key, Bytes32 da, long time) {
        public Entry {
            if (time < 0) {
                throw new IllegalArgumentException("TIME must not be negative");
            }
        }
    }

    public DeletionInfo {
        entries = List.copyOf(entries);
        if (entries.size() > 0xFFFF) {
            throw new IllegalArgumentException("too many entries");
        }
    }

    public static DeletionInfo decode(byte[] data) throws MalformedPacketException {
        ByteReader r = new ByteReader(data);
        r.expect(TYPE_DELETION, "deletion info TYPE");
        r.expect(Protocol.VERSION, "deletion info VER");
        int np = r.u16("NP");
        if ((long) np * ENTRY_SIZE != r.remaining()) {
            throw new MalformedPacketException("NP " + np + " does not match the packet length");
        }
        Entry[] entries = new Entry[np];
        for (int i = 0; i < np; i++) {
            entries[i] = new Entry(r.bytes32("KEY"), r.bytes32("DA"), r.u64("TIME"));
        }
        return new DeletionInfo(List.of(entries));
    }

    @Override
    public byte type() {
        return TYPE_DELETION;
    }

    @Override
    public byte[] encode() {
        ByteWriter w = new ByteWriter(HEADER_SIZE + entries.size() * ENTRY_SIZE).u8(TYPE_DELETION)
                .u8(Protocol.VERSION).u16(entries.size());
        for (Entry e : entries) {
            w.bytes32(e.key()).bytes32(e.da()).u64(e.time());
        }
        return w.toByteArray();
    }
}
