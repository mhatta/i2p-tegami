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

import java.util.List;

/**
 * The record of a sent mail. Each recipient gets a copy of their own, and
 * {@link #recipients} says how far each of these got.
 *
 * @param from the identity's address, or {@code null} for anonymous mail
 * @param via the identity whose account a mail program sent anonymous mail through, or {@code null}
 * @param time when it was last sent, in milliseconds
 * @param recipients at least one, those under To first and those under Bcc last
 * @param kept whether its content is kept ({@link TegamiClient#sentContent})
 */
public record SentMail(String id, String from, String via, String subject, boolean signed, long time,
        List<Recipient> recipients, boolean kept) {

    /** How far sending got. */
    public enum State {
        /** Not begun; see {@link Recipient#due}. */
        WAITING,
        SENDING,
        SENT,
        FAILED
    }

    /** Under which header a recipient was named; the others are not told of those under {@code BCC}. */
    public enum Kind {
        TO,
        CC,
        BCC
    }

    /**
     * One recipient.
     *
     * @param address {@code tg1...}, without the domain
     * @param due when their copy goes out, in milliseconds, if it is {@code WAITING}; else {@code null}
     * @param error why it failed, or {@code null}
     * @param fragments into how many fragments it was cut, or {@code null} until sent
     * @param privateMailbox whether it went to a private mailbox, or {@code null} until sent
     * @param watched whether it is looked for whether the recipient received it: so if
     *     {@link Settings#confirmDelivery} was on when it was sent
     * @param progress how far it is while it is {@code SENDING}, else {@code null}
     * @param delivered when the recipient was found to have received it, or {@code null}
     */
    public record Recipient(String address, Kind kind, State state, Long due, String error, Integer fragments,
            Boolean privateMailbox, boolean watched, Progress progress, Long delivered) {
    }

    /** How many of a mail's fragments are stored so far. */
    public record Progress(int stored, int of) {
    }

    /**
     * How far the mail got as a whole: {@code SENDING} until each copy is sent
     * or failed, and then {@code FAILED} if one of them did.
     */
    public State state() {
        boolean failed = false;
        for (Recipient r : recipients) {
            if (r.state() == State.WAITING || r.state() == State.SENDING) {
                return State.SENDING;
            }
            failed |= r.state() == State.FAILED;
        }
        return failed ? State.FAILED : State.SENT;
    }

    /** The first recipient's address. */
    public String to() {
        return recipients.get(0).address();
    }

    /** Why the first copy that failed did, or {@code null}. */
    public String error() {
        for (Recipient r : recipients) {
            if (r.error() != null) {
                return r.error();
            }
        }
        return null;
    }

    /** How many copies are in this state. */
    public int count(State state) {
        return (int) recipients.stream().filter(r -> r.state() == state).count();
    }

    /** Whether it is looked for whether the recipients received it. */
    public boolean watched() {
        return recipients.stream().anyMatch(Recipient::watched);
    }

    /** When the last recipient was found to have received it, or {@code null} while one was not. */
    public Long delivered() {
        long last = 0;
        for (Recipient r : recipients) {
            if (r.delivered() == null) {
                return null;
            }
            last = Math.max(last, r.delivered());
        }
        return last;
    }
}
