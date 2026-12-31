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

import java.time.Duration;

import i2p.tegami.protocol.Protocol;

/**
 * Mail-layer parameters. {@link #DEFAULT} follows the spec; values marked
 * pending there are proposals for M5.
 *
 * @param kemLifetime validity of an encryption key (spec 4.1: 30 days, pending)
 * @param rotateBefore a new encryption key is made at least this long before the
 *        current one expires, and up to half as long again (spec 3.3: 7 days)
 * @param pairValid how long a private mailbox is used after its secret was
 *        last received (spec 9.1: 90 days, pending)
 * @param bundleRepublish key bundle republication period (spec 9.7: 24 hours, pending)
 * @param bundleMaxAge a cached bundle older than this is fetched again (spec 9.2: 24 hours)
 * @param bundlePow proof of work this node asks for in its own bundle (pending)
 * @param powFloor network-wide minimum proof of work, used for Email packets
 *        and for private mailboxes (spec 5.1, 5.5)
 * @param storeAttempts attempts for each store before a send fails (spec 9.2)
 * @param retryDelay delay before the first retry; doubled each time, up to ten times as long
 * @param retention spec RETENTION, 100 days
 * @param maxIndexRounds Index fetches per mailbox and epoch in one poll that
 *        bring new entries but no mail for the reader; each returns at most
 *        100 entries per node (spec 7.3)
 */
public record MailConfig(Duration kemLifetime, Duration rotateBefore, Duration pairValid,
        Duration bundleRepublish, Duration bundleMaxAge, int bundlePow, int powFloor, int storeAttempts,
        Duration retryDelay, Duration retention, int maxIndexRounds) {

    public static final MailConfig DEFAULT = new MailConfig(Duration.ofDays(30), Duration.ofDays(7),
            Duration.ofDays(90), Duration.ofHours(24), Duration.ofHours(24), 16, Protocol.POW_FLOOR, 7, Duration.ofMinutes(1),
            Protocol.RETENTION, 10);

    public MailConfig {
        if (kemLifetime.compareTo(Protocol.BUNDLE_MAX_VALIDITY) > 0 || rotateBefore.compareTo(kemLifetime) >= 0
                || bundlePow < 0 || bundlePow > 255 || powFloor < 0 || storeAttempts < 1 || maxIndexRounds < 1) {
            throw new IllegalArgumentException("bad mail parameters");
        }
    }

    public MailConfig withPow(int bundlePow, int powFloor) {
        return new MailConfig(kemLifetime, rotateBefore, pairValid, bundleRepublish, bundleMaxAge, bundlePow,
                powFloor, storeAttempts, retryDelay, retention, maxIndexRounds);
    }
}
