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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import i2p.tegami.transport.i2cp.I2cpConfig;
import i2p.tegami.transport.i2cp.I2cpTransport;

/**
 * The transport contract over a real I2P router (Java I2P or i2pd), through
 * I2CP and Datagram2. Runs only when a router is given:
 *
 * <pre>
 * TEGAMI_I2CP=127.0.0.1:7654 ./gradlew :tegami-transport:test
 * </pre>
 *
 * All three nodes use the router at {@code TEGAMI_I2CP}, with zero-hop tunnels:
 * the router delivers between its own destinations, so the test needs no
 * connection to the I2P network. With {@code TEGAMI_I2CP_B} set, the second
 * node uses that router instead and normal tunnels, so the datagrams cross the
 * I2P network; allow a few minutes for tunnels and lease sets.
 */
@EnabledIfEnvironmentVariable(named = "TEGAMI_I2CP", matches = ".+")
class I2cpTransportContractTest extends TransportContractTest {
    static final java.util.Map<String, String> ZERO_HOP = java.util.Map.of(
            "inbound.length", "0", "outbound.length", "0",
            "inbound.quantity", "1", "outbound.quantity", "1");

    @Override
    Harness open() throws Exception {
        String b = System.getenv("TEGAMI_I2CP_B");
        boolean oneRouter = b == null || b.isEmpty();
        I2cpConfig a = I2cpConfig.parse(System.getenv("TEGAMI_I2CP"));
        if (oneRouter) {
            a = new I2cpConfig(a.host(), a.port(), ZERO_HOP);
        }
        I2cpConfig cb = oneRouter ? a : I2cpConfig.parse(b);
        Path dir = Files.createTempDirectory("tegami-i2cp");
        Transport[] nodes = {
            I2cpTransport.open(a, dir.resolve("a.dat")),
            I2cpTransport.open(cb, dir.resolve("b.dat")),
            I2cpTransport.open(a, dir.resolve("c.dat"))};
        RealScheduler s = new RealScheduler(4);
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
                return f.get(maxMillis, TimeUnit.MILLISECONDS);
            }

            @Override
            public void settle(long millis) throws InterruptedException {
                Thread.sleep(millis);
            }

            @Override
            public void close() {
                for (Transport t : nodes) {
                    t.close();
                }
                s.close();
            }
        };
    }
}
