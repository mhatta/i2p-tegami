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

import java.util.concurrent.CompletableFuture;

import i2p.tegami.transport.sim.NetworkConditions;
import i2p.tegami.transport.sim.SimNetwork;

/** The transport contract on the simulated network, in virtual time. */
class SimTransportContractTest extends TransportContractTest {

    @Override
    Harness open() {
        VirtualScheduler s = new VirtualScheduler(1_797_400_000_000L);
        SimNetwork net = new SimNetwork(s, new NetworkConditions(50, 300, 0), 42);
        Transport[] nodes = {net.addNode(), net.addNode(), net.addNode()};
        return new Harness() {
            @Override
            public Transport node(int i) {
                return nodes[i];
            }

            @Override
            public Scheduler scheduler() {
                return s;
            }

            @Override
            public <T> T await(CompletableFuture<T> f, long maxMillis) throws Exception {
                s.runUntil(f::isDone, maxMillis);
                if (!f.isDone()) {
                    throw new AssertionError("not done after " + maxMillis + " ms of virtual time");
                }
                return f.get();
            }

            @Override
            public void settle(long millis) {
                s.advance(millis);
            }

            @Override
            public void close() {
                for (Transport t : nodes) {
                    t.close();
                }
            }
        };
    }
}
