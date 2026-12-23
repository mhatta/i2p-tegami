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

import java.util.Locale;

/** Whether mail goes through relays (spec 9.3; the {@code relays} setting). */
public enum RelayMode {
    /** Through relays when enough are known, else directly (the default). */
    AUTO,
    /** Through relays only; nothing is sent while too few are known. */
    ALWAYS,
    /** Directly. */
    OFF;

    /** The name in the settings: {@code auto}, {@code always} or {@code off}. */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The mode with that name, or {@code null}. */
    public static RelayMode of(Object key) {
        for (RelayMode m : values()) {
            if (m.key().equals(key)) {
                return m;
            }
        }
        return null;
    }
}
