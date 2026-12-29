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

package i2p.tegami.protocol;

import java.time.Duration;

/**
 * Fixed protocol constants (spec appendix A). Values still marked pending in
 * the specification live in {@link ProtocolParams} so they can be changed
 * without touching the code.
 */
public final class Protocol {
    private Protocol() {
    }

    /** {@code VER} of every packet but key bundles and fragments, which have version 2. */
    public static final int VERSION = 0x01;

    /** Cipher suite PQ1. */
    public static final int SUITE_PQ1 = 0x01;

    /** Largest payload of one Datagram2 (spec 6.1). */
    public static final int MAX_DGRAM = 30_720;

    /** {@code RETENTION}: how long stored data and deletion records are kept (spec 7.7). */
    public static final Duration RETENTION = Duration.ofDays(100);

    /** Kademlia bucket size and replication factor {@code K} (spec 6.3). */
    public static final int K = 20;
    /**
     * {@code POW_FLOOR}: the least proof of work, in bits, that storage nodes
     * take for an Email packet and for an Index entry. The bound is what the
     * largest mail costs an honest sender: 3,000 fragments with two proofs
     * each are 25 million hashes, seconds on a PC and minutes on a phone.
     */
    public static final int POW_FLOOR = 12;

    /**
     * {@code BUNDLE_POW}: the least proof of work, in bits, that storage nodes
     * take for a key bundle. An identity stores one a day, so this can be more
     * than {@link #POW_FLOOR}: half a second on a phone.
     */
    public static final int BUNDLE_POW = 18;

    /** Longest validity period of a key bundle (spec 4.3). */
    public static final Duration BUNDLE_MAX_VALIDITY = Duration.ofDays(90);

    /** A bundle whose {@code FROM} is further in the future than this is refused by storage nodes. */
    public static final Duration BUNDLE_MAX_FUTURE = Duration.ofDays(1);

    /** {@code CERT_RETENTION}: how long storage nodes keep a certificate after it was last stored. */
    public static final Duration CERT_RETENTION = Duration.ofDays(400);

    /** Most entries in one Index response (spec 7.3). */
    public static final int INDEX_RESPONSE_MAX = 100;

    /** One day in milliseconds; epochs {@code d} count UTC days since 1970-01-01. */
    public static final long EPOCH_MILLIS = 86_400_000L;

    /** Returns the epoch {@code d} for a Unix time in milliseconds. */
    public static long epoch(long timeMillis) {
        if (timeMillis < 0) {
            throw new IllegalArgumentException("time before 1970");
        }
        return timeMillis / EPOCH_MILLIS;
    }
}
