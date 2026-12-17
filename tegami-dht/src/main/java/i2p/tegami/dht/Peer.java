/*
 * Copyright (C) 2009  HungryHobo@mail.i2p
 * Copyright (C) 2026  Masayuki Hatta <mhatta@mhatta.org>
 *
 * This file is part of I2P-Tegami. It is derived from I2P-Bote.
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

package i2p.tegami.dht;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;

/**
 * A node in the routing table: its destination, ID and how it has been
 * answering. Derived from Bote's {@code KademliaPeer}.
 *
 * <p>After a request goes unanswered the peer is locked for 2 minutes, then
 * 4, 8 and so on, so that lookups pass it over; {@link RoutingTable} removes
 * it after {@link DhtConfig#maxFailures()} failures in a row (spec 6.3).
 * Not thread safe: {@link RoutingTable} guards it.
 */
public final class Peer {
    private final I2PDestination destination;
    private final Bytes32 id;
    private final long firstSeen;
    private long lastSeen;
    private int failures;
    private long lockedUntil;

    Peer(I2PDestination destination, long now) {
        this.destination = destination;
        this.id = destination.nodeId();
        this.firstSeen = now;
        this.lastSeen = now;
    }

    public I2PDestination destination() {
        return destination;
    }

    public Bytes32 id() {
        return id;
    }

    public long firstSeen() {
        return firstSeen;
    }

    public long lastSeen() {
        return lastSeen;
    }

    /** Requests in a row that went unanswered. */
    public int failures() {
        return failures;
    }

    public boolean isLocked(long now) {
        return lockedUntil > now;
    }

    void seen(long now) {
        lastSeen = Math.max(lastSeen, now);
    }

    void responded(long now) {
        seen(now);
        failures = 0;
        lockedUntil = 0;
    }

    void noResponse(long now) {
        failures++;
        long minutes = 1L << Math.min(failures, 10);
        lockedUntil = now + minutes * 60_000L;
    }

    @Override
    public String toString() {
        return "Peer[" + destination.b32() + ", failures=" + failures + "]";
    }
}
