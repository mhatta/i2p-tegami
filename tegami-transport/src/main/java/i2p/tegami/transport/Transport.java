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

import i2p.tegami.protocol.I2PDestination;

/**
 * Sends and receives single datagrams between I2P destinations (spec 6.1).
 * <p>
 * Delivery is unreliable and unordered. The sender of every received datagram
 * is authenticated by the transport (Datagram2 carries the sender's
 * destination and a signature), so higher layers may trust {@code from}.
 */
public interface Transport extends AutoCloseable {

    /** This node's destination. */
    I2PDestination localDestination();

    /**
     * Sends one datagram. Returns once it has been handed to the network; it
     * may still be lost.
     *
     * @throws TransportException if the payload exceeds {@code MAX_DGRAM} or
     *         the transport is closed or disconnected
     */
    void send(I2PDestination to, byte[] payload) throws TransportException;

    /** Sets the receiver of incoming datagrams. Called from transport threads. */
    void setHandler(DatagramHandler handler);

    /**
     * The 32-byte Ed25519 seed of this destination's signing key, which also
     * signs the node record (spec 6.2), or {@code null} if this transport
     * cannot give it.
     */
    default byte[] signingSeed() {
        return null;
    }

    /** Whether datagrams can be sent and received now. */
    enum Connection {
        UP,
        /** Lost, and being made again. */
        CONNECTING,
        /** Lost; it is tried again after a while, or at once with {@link #reconnectNow}. */
        DOWN
    }

    /** A transport that can lose its connection, as when the router stops, makes it again by itself. */
    default Connection connection() {
        return Connection.UP;
    }

    /** Why there is no connection, or {@code null}. */
    default String connectionProblem() {
        return null;
    }

    /** Ends the wait before the next attempt, if the connection is {@link Connection#DOWN}. */
    default void reconnectNow() {
    }

    /** Has {@code task} run each time a lost connection was made again, on a thread of the transport's. */
    default void onReconnect(Runnable task) {
    }

    @Override
    void close();
}
