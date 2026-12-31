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
 * When to tell of new mail. It does not only come while [Checker] looks: the
 * rest of a long mail is fetched after that, and a look that the app began may
 * end when the user has left it. So whoever comes by asks, and what counts is how
 * much unseen mail there was when anybody last asked.
 */
class NewMail {
    /** Unknown when the process starts: what came before then was told of, or seen. */
    private var known: Int? = null

    /**
     * @param unseen how many mails are unseen now
     * @param shown whether the user is looking at the app, and sees for themselves
     * @return whether to tell of them
     */
    @Synchronized
    fun came(unseen: Int, shown: Boolean): Boolean {
        val before = known
        known = unseen
        return !shown && before != null && unseen > before
    }
}
