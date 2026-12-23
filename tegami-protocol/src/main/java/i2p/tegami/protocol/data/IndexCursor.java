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

import i2p.tegami.protocol.Bytes32;

/**
 * A position in an Index, which is read newest first (spec 7.3): entries are
 * ordered by {@code TIME} from the newest, then by {@code KEY} from the
 * largest (unsigned). A page holds the entries that come after the cursor in
 * that order; {@link #START} comes before all of them.
 */
public record IndexCursor(long time, Bytes32 key) {
    public static final IndexCursor START = new IndexCursor(0, Bytes32.ZERO);

    public IndexCursor {
        if (time < 0) {
            throw new IllegalArgumentException("time is not negative");
        }
    }

    /** The cursor just past {@code e}. */
    public static IndexCursor after(IndexPacket.Entry e) {
        return new IndexCursor(e.time(), e.key());
    }

    /** Whether this is {@link #START}. */
    public boolean isStart() {
        return time == 0 && key.equals(Bytes32.ZERO);
    }

    /** Whether {@code e} comes after this cursor, that is, belongs to the next page. */
    public boolean admits(IndexPacket.Entry e) {
        if (isStart()) {
            return true;
        }
        if (e.time() != time) {
            return e.time() < time;
        }
        return compareUnsigned(e.key(), key) < 0;
    }

    /** Newest first, then the largest {@code KEY} first. */
    public static int newestFirst(IndexPacket.Entry a, IndexPacket.Entry b) {
        int c = Long.compare(b.time(), a.time());
        return c != 0 ? c : compareUnsigned(b.key(), a.key());
    }

    static int compareUnsigned(Bytes32 a, Bytes32 b) {
        byte[] x = a.bytes();
        byte[] y = b.bytes();
        for (int i = 0; i < x.length; i++) {
            int c = Integer.compare(x[i] & 0xFF, y[i] & 0xFF);
            if (c != 0) {
                return c;
            }
        }
        return 0;
    }
}
