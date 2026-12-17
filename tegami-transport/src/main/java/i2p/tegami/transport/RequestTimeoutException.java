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

package i2p.tegami.transport;

import java.util.concurrent.TimeoutException;

import i2p.tegami.protocol.I2PDestination;

/** No response arrived in time (spec 8.1: 30 seconds). */
public class RequestTimeoutException extends TimeoutException {
    private static final long serialVersionUID = 1L;

    private final transient I2PDestination peer;

    public RequestTimeoutException(I2PDestination peer, byte type) {
        super("no response to " + (char) type + " from " + peer);
        this.peer = peer;
    }

    public I2PDestination peer() {
        return peer;
    }
}
