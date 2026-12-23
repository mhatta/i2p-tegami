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

/**
 * The settings kept in the store.
 *
 * @param keepSentContent whether the content of sent mail is kept once it is sent
 * @param autoLockMinutes minutes without activity before the store locks itself; 0 never
 * @param relays whether mail goes through relays
 * @param delayDeletions whether mail received is deleted from the network only after a random wait (spec 9.8)
 * @param confirmDelivery whether to ask if mail sent has been received
 */
public record Settings(boolean keepSentContent, int autoLockMinutes, RelayMode relays, boolean delayDeletions,
        boolean confirmDelivery) {
}
