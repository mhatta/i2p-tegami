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

package i2p.tegami.mailserver;

import java.util.List;

/**
 * What the SMTP and IMAP servers need from the application. Every method
 * may be called from several connections at once.
 */
public interface MailBackend {

    /**
     * Checks a login: the user is a mail address (or the address without
     * {@code @tegami}), the password one of its application passwords.
     *
     * @return the account, or {@code null} if the login is refused
     * @throws MailException when logins are refused for now (too many
     *         failures), with the reason
     */
    Account login(String user, String password) throws MailException;

    /** Something a mail program did, which keeps the store from locking when idle. */
    void activity();

    /** One identity, as a mail program sees it. */
    interface Account {
        /** The address, {@code tg1…@tegami}. */
        String address();

        /** The folders, INBOX first. */
        List<String> folders();

        /** A folder by its name (INBOX in any case), or {@code null}. */
        Folder folder(String name) throws MailException;

        /** Whether {@code address} is one that mail can be sent to. */
        boolean deliverable(String address);

        /**
         * Sends a message given over SMTP to each recipient.
         *
         * @throws MailException if it is refused, with a reason for the mail program
         */
        void send(List<String> recipients, byte[] message) throws MailException;
    }

    /** A folder. UIDs only grow; a message keeps its UID while it stays in the folder. */
    interface Folder {
        String name();

        long uidValidity();

        long uidNext();

        /** The messages, by growing UID. */
        List<Entry> entries() throws MailException;

        /** The message as RFC 5322 bytes, as long as {@link Entry#size()}. */
        byte[] content(String id) throws MailException;

        void setSeen(String id, boolean seen) throws MailException;

        /**
         * Marks a message as deleted, or takes the mark away. It is kept until
         * the message is expunged, for all connections; but a folder may remove
         * the message at once instead.
         */
        void setDeleted(String id, boolean deleted) throws MailException;

        /** Removes a message from this folder, if it is still there and marked as deleted. */
        void expunge(String id) throws MailException;

        /**
         * Copies a message to another folder.
         *
         * @return its UID there, or -1 if that folder does not take it
         */
        long copyTo(String id, String folder) throws MailException;

        /**
         * Takes a message a mail program appends (APPEND).
         *
         * @return its UID, 0 if it is accepted without being kept (a copy of
         *         mail already recorded), or -1 if the folder does not take it
         */
        long append(byte[] message) throws MailException;
    }

    /** A message in a folder. */
    record Entry(long uid, String id, long internalDate, long size, boolean seen, boolean deleted) {
    }

    /** A refusal, with a reason that can be shown to the user. */
    final class MailException extends Exception {
        private static final long serialVersionUID = 1L;

        public MailException(String message) {
            super(message);
        }

        public MailException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
