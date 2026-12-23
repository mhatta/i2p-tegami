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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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
        reopens(tmp.resolve("a.key"));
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
            reopens(key);
        }
    }

    /**
     * Opens the destination again and closes it. A session left in the router
     * shows at once as "duplicate destination", which fails the test. But the
     * router drops a closed session's tunnel pools a little after it lets the
     * destination in again, and a session that comes back too soon can be left
     * with no tunnels (I2P then waits 5 minutes). So wait a moment first, and
     * if tunnels still do not come, close that attempt and try again.
     */
    static void reopens(Path key) throws Exception {
        TransportException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            Thread.sleep(2_000);
            I2cpTransport t = I2cpTransport.create(config(), key);
            CompletableFuture<TransportException> connecting = CompletableFuture.supplyAsync(() -> {
                try {
                    t.connect();
                    return null;
                } catch (TransportException e) {
                    return e;
                }
            });
            TransportException failed;
            try {
                failed = connecting.get(60, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                t.close();
                connecting.get(2, TimeUnit.MINUTES);
                continue;
            }
            t.close();
            if (failed == null) {
                return;
            }
            if (rootMessage(failed).contains("duplicate")) {
                throw failed;
            }
            last = failed;
        }
        if (last != null) {
            throw last;
        }
        throw new AssertionError("no tunnels for the reopened destination after 3 tries");
    }

    private static String rootMessage(Throwable e) {
        StringBuilder all = new StringBuilder();
        for (Throwable c = e; c != null; c = c.getCause()) {
            all.append(c.getMessage()).append('\n');
        }
        return all.toString();
    }
}
