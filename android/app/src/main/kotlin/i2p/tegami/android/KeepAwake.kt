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

package i2p.tegami.android

/**
 * How long mail on its way may keep the device awake: as long as sending gets
 * on, and [PATIENCE_MS] after that. A long mail can take an hour, but one that
 * cannot be sent must not empty the battery.
 */
class KeepAwake {
    private var parts: Int? = null

    /**
     * To be asked again and again.
     *
     * @param parts how many parts were stored so far, or `null` if nothing is being sent
     * @return whether to stay awake for another [PATIENCE_MS] from now
     */
    fun extend(parts: Int?): Boolean {
        val moved = parts != null && parts != this.parts
        this.parts = parts
        return moved
    }

    companion object {
        /** Blind copies go out within 15 minutes, and a part that got lost is tried again after 10 at most. */
        const val PATIENCE_MS = 25 * 60_000L
    }
}
