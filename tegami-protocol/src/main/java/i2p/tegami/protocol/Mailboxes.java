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

package i2p.tegami.protocol;

import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.Hashes;
import i2p.tegami.crypto.Labels;

/**
 * DHT keys of mailboxes, which change every epoch (spec 9.1).
 *
 * <pre>
 * MBX_pub(AH, d)  = H("tegami/mbx/pub/v1",  AH ‖ u32(d))
 * MBX_pair(P, d)  = H("tegami/mbx/pair/v1", P  ‖ u32(d))
 * </pre>
 */
public final class Mailboxes {
    private Mailboxes() {
    }

    /** The public mailbox of the address with hash {@code ah} in epoch {@code d}. */
    public static Bytes32 pub(Bytes32 ah, long epoch) {
        return Bytes32.of(Hashes.h(Labels.MBX_PUB, ah.bytes(), Bytes.u32(epoch)));
    }

    /** The pair mailbox with secret {@code p} in epoch {@code d}. */
    public static Bytes32 pair(Bytes32 p, long epoch) {
        return Bytes32.of(Hashes.h(Labels.MBX_PAIR, p.bytes(), Bytes.u32(epoch)));
    }
}
