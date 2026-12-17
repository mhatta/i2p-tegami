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

    @Override
    void close();
}
