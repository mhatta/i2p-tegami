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

import java.util.List;

import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.MalformedPacketException;

/** {@code X}: Index entry delete request. {@code MBX[32] ‖ N u8 ‖ N × (KEY[32] ‖ DA[32])}. */
public record IndexDeleteRequest(Bytes32 cid, Bytes32 mailbox, List<Item> items) implements CommPacket {
    public static final int MAX_ITEMS = 0xFF;

    /** One entry to delete, with the {@code DA} that authorises it. */
    public record Item(Bytes32 key, Bytes32 da) {
    }

    public IndexDeleteRequest {
        items = List.copyOf(items);
        if (items.size() > MAX_ITEMS) {
            throw new IllegalArgumentException("at most 255 items");
        }
    }

    @Override
    public byte type() {
        return TYPE_INDEX_DELETE;
    }

    @Override
    public void writeBody(ByteWriter w) {
        w.bytes32(mailbox).u8(items.size());
        for (Item i : items) {
            w.bytes32(i.key()).bytes32(i.da());
        }
    }

    static IndexDeleteRequest readBody(ByteReader r, Bytes32 cid) throws MalformedPacketException {
        Bytes32 mbx = r.bytes32("MBX");
        int n = r.u8("N");
        Item[] items = new Item[n];
        for (int i = 0; i < n; i++) {
            items[i] = new Item(r.bytes32("KEY"), r.bytes32("DA"));
        }
        return new IndexDeleteRequest(cid, mbx, List.of(items));
    }
}
