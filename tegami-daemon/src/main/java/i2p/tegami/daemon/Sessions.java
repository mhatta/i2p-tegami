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

package i2p.tegami.daemon;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.transport.Transport;
import i2p.tegami.transport.TransportException;
import i2p.tegami.transport.i2cp.I2cpConfig;
import i2p.tegami.transport.i2cp.I2cpTransport;

/** Opening I2CP sessions for the measurements, and making sure they can reach each other. */
final class Sessions {
    static final Map<String, String> ZERO_HOP = Map.of("inbound.length", "0", "outbound.length", "0",
            "inbound.quantity", "1", "outbound.quantity", "1");
    private static final byte[] WARM = {'T', 'G', 'w', 'a', 'r', 'm'};

    private Sessions() {
    }

    static I2cpConfig config(String hostPort, boolean zeroHop) {
        I2cpConfig c = I2cpConfig.parse(hostPort);
        return zeroHop ? new I2cpConfig(c.host(), c.port(), ZERO_HOP) : c;
    }

    static Transport open(I2cpConfig c, Path dir, String name) throws TransportException {
        return I2cpTransport.open(c, dir.resolve(name + ".key"));
    }

    /**
     * Sends a ping from {@code a} to {@code b} every 15 seconds until {@code b}
     * answers, for up to {@code maxMillis}. A fresh destination may not be
     * reachable at once (on i2pd its lease set must first be published).
     *
     * @return how long it took
     */
    static long warmUp(Transport a, Transport b, long maxMillis) throws Exception {
        long start = System.currentTimeMillis();
        CompletableFuture<Void> pong = new CompletableFuture<>();
        b.setHandler((from, p) -> {
            if (p.length == WARM.length + 1 && p[WARM.length] == 1) {
                try {
                    b.send(from, pong(2));
                } catch (TransportException e) {
                    // a resend will follow
                }
            }
        });
        a.setHandler((from, p) -> {
            if (p.length == WARM.length + 1 && p[WARM.length] == 2) {
                pong.complete(null);
            }
        });
        I2PDestination to = b.localDestination();
        while (true) {
            a.send(to, pong(1));
            try {
                pong.get(15, TimeUnit.SECONDS);
                break;
            } catch (TimeoutException e) {
                if (System.currentTimeMillis() - start > maxMillis) {
                    throw new TimeoutException("no answer from " + to.b32() + " after warm-up");
                }
            }
        }
        a.setHandler((from, p) -> { });
        b.setHandler((from, p) -> { });
        return System.currentTimeMillis() - start;
    }

    private static byte[] pong(int type) {
        byte[] p = Arrays.copyOf(WARM, WARM.length + 1);
        p[WARM.length] = (byte) type;
        return p;
    }

    static byte[] random(SecureRandom r, int n) {
        byte[] b = new byte[n];
        r.nextBytes(b);
        return b;
    }
}
