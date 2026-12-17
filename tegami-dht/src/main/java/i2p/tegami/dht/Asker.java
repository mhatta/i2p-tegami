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

package i2p.tegami.dht;

import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.comm.CommPacket;
import i2p.tegami.protocol.comm.Response;

/**
 * Sends a request and returns the response. {@link DhtNode} implements it on
 * top of {@code Messenger}, recording answers and timeouts in the routing
 * table on the way.
 */
@FunctionalInterface
interface Asker {
    CompletableFuture<Response> ask(I2PDestination to, Function<Bytes32, ? extends CommPacket> build);
}
