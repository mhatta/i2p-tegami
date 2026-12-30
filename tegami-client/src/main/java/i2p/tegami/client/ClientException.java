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
 * Something the user can do something about. The reason tells an application
 * what to say in its own language; the message says it in English.
 */
public final class ClientException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** What went wrong. */
    public enum Reason {
        /** The store or the screen is locked. */
        LOCKED,
        /** The node is not running yet. */
        NOT_CONNECTED,
        /** There is a store already. */
        ALREADY_SET_UP,
        /** There is no store yet. */
        NOT_SET_UP,
        /** Fewer than 8 characters. */
        PASSWORD_TOO_SHORT,
        WRONG_PASSWORD,
        /** Too many wrong passwords; {@link ClientException#detail} is the wait in seconds. */
        TOO_MANY_ATTEMPTS,
        NO_SUCH_IDENTITY,
        NO_SUCH_MESSAGE,
        BAD_ID,
        BAD_ADDRESS,
        /** An address of the form that was used until 0.3.0; nothing can be sent to it. */
        OLD_ADDRESS,
        /** The copy of a reserve key was given as an address: a secret, which must not go to anybody. */
        COPY_IS_SECRET,
        /** What was typed is no copy of a reserve key, or it is mistyped. */
        BAD_COPY,
        /** It is the copy of the reserve key of another address. */
        OTHER_COPY,
        /** The reserve key is not on this device any more, only in the copy. */
        NO_RESERVE_KEY,
        /** The address is on this device already; its key can be replaced instead. */
        ADDRESS_HERE,
        /** {@link ClientException#detail} is how many there may be. */
        TOO_MANY_RECIPIENTS,
        /** Anonymous mail cannot be signed. */
        ANONYMOUS_SIGNED,
        /** Mail is being fetched or sent; try again when that is done. */
        BUSY,
        /** The content of this sent mail was not kept, so it cannot be sent again. */
        CONTENT_NOT_KEPT,
        /** {@link ClientException#detail} is about how many KiB of attachments fit. */
        TOO_LARGE,
        /** As {@link #TOO_LARGE}; more fits in signed mail once the recipient has written a signed mail. */
        TOO_LARGE_FIRST_MAIL,
        /** The file is no backup, or it is damaged. */
        BAD_BACKUP,
        /** The backup comes from a newer version of Tegami. */
        NEWER_BACKUP,
        /** The mail has moved to another device; see {@link TegamiClient#useHereAgain}. */
        MOVED_AWAY,
        BAD_SETTING
    }

    private final Reason reason;
    private final long detail;

    public ClientException(Reason reason, String message) {
        this(reason, 0, message);
    }

    ClientException(Reason reason, long detail, String message) {
        super(message);
        this.reason = reason;
        this.detail = detail;
    }

    public Reason reason() {
        return reason;
    }

    /** The number that belongs to the reason, or 0. */
    public long detail() {
        return detail;
    }
}
