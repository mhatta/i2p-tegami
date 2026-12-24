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
 * The record of a sent mail.
 *
 * @param from the identity's address, or {@code null} for anonymous mail
 * @param via the identity whose account a mail program sent anonymous mail through, or {@code null}
 * @param time when it was last sent, in milliseconds
 * @param error why it failed, or {@code null}
 * @param fragments into how many fragments it was cut, or {@code null} until sent
 * @param privateMailbox whether it went to a private mailbox, or {@code null} until sent
 * @param watched whether it is looked for whether the recipient received it: so if
 *     {@link Settings#confirmDelivery} was on when it was sent
 * @param delivered when the recipient was found to have received it, or {@code null}
 * @param kept whether its content is kept ({@link TegamiClient#sentContent})
 */
public record SentMail(String id, String from, String via, String to, String subject, boolean signed, long time,
        State state, String error, Integer fragments, Boolean privateMailbox, boolean watched, Long delivered,
        boolean kept) {

    /** How far sending got. */
    public enum State {
        SENDING,
        SENT,
        FAILED
    }
}
