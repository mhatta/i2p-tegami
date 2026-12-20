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


package i2p.tegami.core;

/** A message needs more fragments than the mailbox it goes to allows (spec 8.4). */
public final class MessageTooLargeException extends MailException {
    private static final long serialVersionUID = 1L;

    private final long needed;
    private final int allowed;

    public MessageTooLargeException(long needed, int allowed) {
        super("message needs " + needed + " fragments, at most " + allowed + " allowed here");
        this.needed = needed;
        this.allowed = allowed;
    }

    /** Fragments the message needs. */
    public long needed() {
        return needed;
    }

    /** {@code MAX_FRAGMENTS} or {@code PUB_MAX_FRAGMENTS}, whichever applies. */
    public int allowed() {
        return allowed;
    }
}
