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

/**
 * One mail on its way to one recipient: how far it is, and a way to stop it.
 * What it tells is counted here, and asked of nobody. It holds nothing of the
 * mail.
 */
public final class Sending {
    private int total;
    private int stored;
    private volatile boolean cancelled;
    private volatile boolean failed;

    /** Into how many fragments the mail was cut; 0 before that. */
    public synchronized int total() {
        return total;
    }

    /** How many of them were found to be stored. */
    public synchronized int stored() {
        return stored;
    }

    /**
     * Sends no more fragments. Those that are out stay where they are until
     * they expire: to delete them together would tell the storage nodes that
     * they belong together. If none was left to send, the mail still arrives.
     */
    public void cancel() {
        cancelled = true;
    }

    boolean cancelled() {
        return cancelled;
    }

    /** One fragment could not be stored: the rest is of no use. */
    void fail() {
        failed = true;
    }

    boolean over() {
        return cancelled || failed;
    }

    synchronized void cut(int fragments) {
        total = fragments;
    }

    synchronized void storedOne() {
        stored++;
    }
}
