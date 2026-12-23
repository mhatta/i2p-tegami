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

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.transport.i2cp.I2cpConfig;
import i2p.tegami.transport.i2cp.I2cpTransport;

/**
 * Opening and closing I2CP sessions on a real router: a session closed before
 * or while it connects must not stay in the router. The router refuses a
 * second session for a destination it already has, so opening the same key
 * again shows whether the first is gone. Runs only with {@code TEGAMI_I2CP}.
 */
@EnabledIfEnvironmentVariable(named = "TEGAMI_I2CP", matches = ".+")
class I2cpTransportLifecycleTest {
    @TempDir
    Path tmp;

    static I2cpConfig config() {
        I2cpConfig hp = I2cpConfig.parse(System.getenv("TEGAMI_I2CP"));
        return new I2cpConfig(hp.host(), hp.port(), I2cpTransportContractTest.ZERO_HOP);
    }

    @Test
    void aClosedSessionDoesNotConnect() throws Exception {
        I2cpTransport t = I2cpTransport.create(config(), tmp.resolve("a.key"));
        t.close();
        assertThrows(TransportException.class, t::connect);
        I2cpTransport.open(config(), tmp.resolve("a.key")).close();
    }

    @Test
    void closingWhileConnectingLeavesNoSession() throws Exception {
        Path key = tmp.resolve("b.key");
        // the router refuses a second session for the same destination
        Transport first = I2cpTransport.open(config(), key);
        try {
            boolean refused;
            try {
                I2cpTransport.open(config(), key).close();
                refused = false;
            } catch (TransportException e) {
                refused = true;
            }
            assumeTrue(refused, "this router accepts two sessions for one destination");
        } finally {
            first.close();
        }
        for (long delay : new long[] {0, 20, 200}) {
            I2cpTransport t = I2cpTransport.create(config(), key);
            CompletableFuture<Void> connecting = CompletableFuture.runAsync(() -> {
                try {
                    t.connect();
                } catch (TransportException e) {
                    // expected when the close came first
                }
            });
            Thread.sleep(delay);
            t.close();
            connecting.get(2, TimeUnit.MINUTES);
            // the closed session is gone: the same destination opens again
            I2cpTransport.open(config(), key).close();
        }
    }

    /**
     * The Java router, 50 ms after it refused a session, removes whatever
     * session the destination has by then. Opened again right after a
     * refusal, the destination must still get its tunnels.
     */
    @Test
    void reopensRightAfterARefusedSession() throws Exception {
        Path key = tmp.resolve("c.key");
        for (int i = 0; i < 5; i++) {
            Transport first = I2cpTransport.open(config(), key);
            try {
                I2cpTransport.open(config(), key).close();
            } catch (TransportException e) {
                // refused; a router may also accept it
            }
            first.close();
            I2cpTransport t = I2cpTransport.create(config(), key);
            CompletableFuture<Void> connecting = CompletableFuture.runAsync(() -> {
                try {
                    t.connect();
                } catch (TransportException e) {
                    throw new CompletionException(e);
                }
            });
            try {
                connecting.get(2, TimeUnit.MINUTES);
            } finally {
                t.close();
            }
        }
    }
}
