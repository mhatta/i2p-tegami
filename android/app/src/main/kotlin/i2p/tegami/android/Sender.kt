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

import i2p.tegami.client.ContactEntry

/**
 * Who a mail is from. Only the signature says that; the From header holds
 * whatever the sender wrote there.
 */
sealed interface Sender {
    /** Signed by someone in the address book. */
    data class Known(val name: String, val address: String) : Sender

    /**
     * Signed by an address that is not in the address book.
     *
     * @property claims the name in the From header, if any
     * @property posesAs whether a contact goes by that name, with another address
     */
    data class Unknown(val address: String, val claims: String?, val posesAs: Boolean) : Sender

    /** Not signed. */
    data object Anonymous : Sender

    companion object {
        fun of(from: String?, signer: String?, contacts: List<ContactEntry>): Sender {
            if (signer == null) {
                return Anonymous
            }
            contacts.find { it.address == signer }?.let { return Known(it.name, signer) }
            val claims = displayName(from)
            return Unknown(signer, claims, claims != null && contacts.any { sameName(it.name, claims) })
        }

        /** The name in `Name <address>`, or null. */
        internal fun displayName(from: String?): String? {
            val name = (from ?: return null).substringBeforeLast('<', "").trim()
                .removeSurrounding("\"").replace("\\\"", "\"").replace("\\\\", "\\")
            return name.trim().ifEmpty { null }
        }

        /** Whether two names look alike: case, width and spaces aside. */
        private fun sameName(a: String, b: String) = plain(a) == plain(b)

        private fun plain(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)
            .filterNot { it.isWhitespace() || Character.getType(it) == Character.FORMAT.toInt() }.lowercase()
    }
}

/** `tg1q7h…k5wx`: enough to tell addresses apart in a list, not to trust one. */
fun shortAddress(a: String): String = if (a.length <= 14) a else a.take(7) + "…" + a.takeLast(4)
