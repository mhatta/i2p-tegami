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

package i2p.tegami.echo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.concurrent.CountDownLatch;

import i2p.tegami.client.ClientConfig;
import i2p.tegami.client.TegamiClient;
import i2p.tegami.crypto.DataLock;
import i2p.tegami.crypto.PrivateFile;
import i2p.tegami.crypto.ReserveCopy;
import i2p.tegami.transport.RealScheduler;

/**
 * {@code tegami-echo [--config FILE] [--show-reserve-key]}: answers mail until
 * it is stopped. The default configuration file is {@code echo.conf} in the
 * current directory.
 */
public final class EchoMain {
    private static final String VERSION = EchoMain.class.getPackage().getImplementationVersion() == null ? "dev"
            : EchoMain.class.getPackage().getImplementationVersion();

    private EchoMain() {
    }

    public static void main(String[] args) throws Exception {
        Path conf = Path.of("echo.conf");
        boolean reserve = false;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--config") && i + 1 < args.length) {
                conf = Path.of(args[++i]);
            } else if (args[i].equals("--show-reserve-key")) {
                reserve = true;
            } else if (args[i].equals("--version")) {
                System.out.println("tegami-echo " + VERSION);
                return;
            } else {
                System.err.println("usage: tegami-echo [--config FILE] [--show-reserve-key] [--version]");
                System.exit(2);
            }
        }
        EchoConfig c = EchoConfig.load(conf);
        // keep the I2P client library's own files (logs) under the data directory
        if (System.getProperty("i2p.dir.base") == null) {
            System.setProperty("i2p.dir.base", c.dataDir().resolve("i2p").toAbsolutePath().toString());
        }
        Files.createDirectories(c.dataDir());
        PrivateFile.restrict(c.dataDir());
        DataLock lock = DataLock.take(c.dataDir());
        RealScheduler scheduler = new RealScheduler(4);
        TegamiClient client = new TegamiClient(new ClientConfig(c.dataDir(), c.builtinNodes(), c.sendRateKiB() * 1024L,
                null, ClientConfig.AutoLock.SCREEN), scheduler);
        SecureRandom random = new SecureRandom();
        if (reserve) {
            try {
                showReserveKey(client, c, random);
            } finally {
                client.close();
                lock.close();
            }
            return;
        }
        Echo echo = new Echo(c, client, scheduler, random, () -> {
            try {
                return Files.getFileStore(c.dataDir()).getUsableSpace();
            } catch (IOException e) {
                return 0; // better no mail than a full disk
            }
        });
        try {
            echo.open(random);
        } catch (IOException | RuntimeException e) {
            echo.close();
            lock.close();
            throw e;
        }
        System.out.println("tegami-echo " + VERSION + " answers mail to " + echo.address() + "@tegami");
        client.connect(c.i2cp());
        CountDownLatch stop = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            echo.close();
            stop.countDown();
        }, "Tegami-shutdown"));
        stop.await();
    }

    private static void showReserveKey(TegamiClient client, EchoConfig c, SecureRandom random) throws IOException {
        if (!client.status().initialized()) {
            throw new IOException("there is no address yet: start tegami-echo once without this option");
        }
        Echo.openStore(client, c, random);
        String address = client.identities().get(0).address().toString();
        ReserveCopy copy = client.reserveCopy(address, new byte[0]);
        System.out.println("The reserve key of " + address + "@tegami. Write it down, and do not keep it on this machine:");
        System.out.println();
        System.out.println(copy.grouped());
        copy.destroy();
    }
}
