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
 * A received mail in a list.
 *
 * @param from the From header, which the sender chose freely
 * @param signer the address that signed it, or {@code null} for anonymous mail: the only thing that says who wrote it
 * @param date the Date header as it came
 * @param received when it was received, in milliseconds
 * @param size the size of the message in bytes
 * @param seen whether it was opened
 * @param place where the user has it
 */
public record MessageSummary(String id, String from, String signer, String subject, String date, long received,
        int attachments, int size, boolean seen, Place place) {

    /** Where a message is; it stays on this computer in each of them. */
    public enum Place {
        INBOX,
        /**
         * In the inbox, but marked as deleted by a mail program, which has not
         * yet said to remove it: shown in the trash, where it can be put back.
         */
        MARKED,
        TRASH
    }
}
