/*
 * Copyright (C) 2009  HungryHobo@mail.i2p
 * Copyright (C) 2026  Masayuki Hatta <mhatta@mhatta.org>
 *
 * This file is part of I2P-Tegami. It is derived from I2P-Bote.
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

package i2p.tegami.crypto.store;

/**
 * Ported from I2P-Bote's {@code i2p.bote.fileencryption.PasswordCacheListener}.
 */
public interface PasswordCacheListener {

    /**
     * Called after the user enters a password (which may or may not be correct),
     * but before any encrypted files are accessed.
     */
    void passwordProvided();

    /** Called when the user chooses to clear the password, or the cache expires. */
    void passwordCleared();
}
