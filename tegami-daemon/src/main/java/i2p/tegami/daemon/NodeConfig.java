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

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

import i2p.tegami.transport.i2cp.I2cpConfig;

/**
 * The node's configuration file ({@code tegami.conf}, a Java properties
 * file). Relative paths are taken from the directory of the file.
 *
 * <pre>
 * i2cp = 127.0.0.1:7654
 * i2cp.option.inbound.length = 3     (any I2CP session option, passed through)
 * data.dir = data
 * builtin.nodes = builtin-nodes.txt
 * admin.port = 7673                  (0 = off; always 127.0.0.1)
 * send.rate = 0                      (KiB/s of outgoing datagrams; 0 = no limit)
 * </pre>
 */
public record NodeConfig(I2cpConfig i2cp, Path dataDir, Path builtinNodes, int adminPort, int sendRateKiB) {
    static final String OPTION_PREFIX = "i2cp.option.";
    /** The name of the node's tunnels in the router's console, unless the configuration sets one. */
    static final String NICKNAME = "Tegami-node";
    /**
     * The admin interface's default port, in the range I2P keeps for plugins
     * (7672-7679; 7672 is Railroad's). 7660 was used before, but Java I2P's
     * POP3 proxy listens there.
     */
    public static final int DEFAULT_ADMIN_PORT = 7673;

    public static NodeConfig load(Path file) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        Path base = file.toAbsolutePath().getParent();
        return parse(p, base);
    }

    static NodeConfig parse(Properties p, Path base) throws IOException {
        try {
            I2cpConfig hostPort = I2cpConfig.parse(p.getProperty("i2cp", "127.0.0.1:7654").strip());
            Map<String, String> options = new LinkedHashMap<>();
            // the router lists the node's tunnels under this name, apart from the plugin's ("Tegami")
            options.put("inbound.nickname", NICKNAME);
            options.put("outbound.nickname", NICKNAME);
            for (String k : p.stringPropertyNames()) {
                if (k.startsWith(OPTION_PREFIX)) {
                    options.put(k.substring(OPTION_PREFIX.length()), p.getProperty(k).strip());
                }
            }
            I2cpConfig i2cp = new I2cpConfig(hostPort.host(), hostPort.port(), options);
            Path data = base.resolve(p.getProperty("data.dir", "data").strip());
            Path builtins = base.resolve(p.getProperty("builtin.nodes", "builtin-nodes.txt").strip());
            int admin = Integer.parseInt(p.getProperty("admin.port", String.valueOf(DEFAULT_ADMIN_PORT)).strip());
            if (admin < 0 || admin > 65535) {
                throw new IllegalArgumentException("admin.port out of range: " + admin);
            }
            int rate = Integer.parseInt(p.getProperty("send.rate", "0").strip());
            if (rate < 0) {
                throw new IllegalArgumentException("send.rate must not be negative: " + rate);
            }
            return new NodeConfig(i2cp, data, builtins, admin, rate);
        } catch (IllegalArgumentException e) {
            throw new IOException("bad configuration: " + e.getMessage(), e);
        }
    }
}
