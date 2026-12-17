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
import java.util.concurrent.CountDownLatch;

import i2p.tegami.dht.BuiltinNodes;

/**
 * {@code tegami-node [--config FILE]}: runs a headless node until stopped.
 * The default configuration file is {@code tegami.conf} in the current
 * directory.
 */
public final class NodeMain {
    private NodeMain() {
    }

    public static void main(String[] args) throws Exception {
        Path conf = Path.of("tegami.conf");
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--config") && i + 1 < args.length) {
                conf = Path.of(args[++i]);
            } else if (args[i].equals("--version")) {
                System.out.println("tegami-node " + NodeDaemon.VERSION);
                return;
            } else {
                System.err.println("usage: tegami-node [--config FILE] [--version]");
                System.exit(2);
            }
        }
        NodeConfig config = NodeConfig.load(conf);
        // keep the I2P client library's own files (logs) under the data directory
        if (System.getProperty("i2p.dir.base") == null) {
            System.setProperty("i2p.dir.base", config.dataDir().resolve("i2p").toAbsolutePath().toString());
        }
        NodeDaemon node = NodeDaemon.start(config);
        System.out.println("tegami-node " + NodeDaemon.VERSION + " running as " + node.destination().b32());
        System.out.println("destination for a built-in nodes list:");
        System.out.println(BuiltinNodes.encode(node.destination()));
        CountDownLatch stop = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            node.close();
            stop.countDown();
        }, "Tegami-shutdown"));
        stop.await();
    }
}
