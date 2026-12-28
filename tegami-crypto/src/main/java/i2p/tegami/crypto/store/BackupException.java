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

package i2p.tegami.crypto.store;

import java.io.IOException;

/** A file is no backup that can be read; an {@link IOException} of another class is the disk's. */
public final class BackupException extends IOException {
    private static final long serialVersionUID = 1L;

    private final boolean newer;

    public BackupException(String message) {
        this(message, false);
    }

    /** @param newer whether a newer version of Tegami made it, and could read it */
    public BackupException(String message, boolean newer) {
        super(message);
        this.newer = newer;
    }

    public boolean newer() {
        return newer;
    }
}
