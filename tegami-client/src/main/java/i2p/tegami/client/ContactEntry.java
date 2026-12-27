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

package i2p.tegami.client;

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.InvalidAddressException;

/** Someone in the address book: {@code address} is {@code tg1...} without the domain. */
public record ContactEntry(String name, String address) {
    /** Whether the address is of the form that was used until 0.3.0: nothing can be sent to it. */
    public boolean old() {
        return isOld(address);
    }

    /** {@link #old} for any address. */
    public static boolean isOld(String address) {
        try {
            return Address.parseAny(address).isOld();
        } catch (InvalidAddressException e) {
            return false;
        }
    }
}
