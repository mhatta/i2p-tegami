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

package i2p.tegami.transport.i2cp;

import java.util.Map;
import java.util.Properties;

/**
 * Where the I2P router is and how to configure the session.
 *
 * @param host    I2CP host of the router
 * @param port    I2CP port of the router (7654 for Java I2P and i2pd)
 * @param options extra I2CP options, e.g. tunnel lengths; they override the defaults
 */
public record I2cpConfig(String host, int port, Map<String, String> options) {

    /** A router on this machine. */
    public static final I2cpConfig LOCAL = new I2cpConfig("127.0.0.1", 7654, Map.of());

    public I2cpConfig {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("bad port " + port);
        }
        options = Map.copyOf(options);
    }

    /** Parses {@code host:port}. */
    public static I2cpConfig parse(String hostPort) {
        int i = hostPort.lastIndexOf(':');
        if (i <= 0) {
            throw new IllegalArgumentException("expected host:port, got " + hostPort);
        }
        return new I2cpConfig(hostPort.substring(0, i), Integer.parseInt(hostPort.substring(i + 1)), Map.of());
    }

    /** The I2CP session options: Tegami's defaults (spec 6.1) and then {@link #options()}. */
    Properties sessionProperties() {
        Properties p = new Properties();
        p.setProperty("i2cp.tcp.host", host);
        p.setProperty("i2cp.tcp.port", Integer.toString(port));
        // spec 6.1, SHOULD: ML-KEM-768 + X25519, and X25519
        p.setProperty("i2cp.leaseSetEncType", "6,4");
        p.setProperty("i2cp.destination.sigType", "EdDSA_SHA512_Ed25519");
        p.setProperty("i2cp.fastReceive", "true");
        // payloads are ciphertext; gzip only costs CPU
        p.setProperty("i2cp.gzip", "false");
        p.setProperty("inbound.nickname", "Tegami");
        p.setProperty("outbound.nickname", "Tegami");
        options.forEach(p::setProperty);
        return p;
    }
}
