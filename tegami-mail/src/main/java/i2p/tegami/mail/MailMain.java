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

package i2p.tegami.mail;

import java.io.IOException;
import java.io.InputStream;
import java.net.BindException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;

import i2p.tegami.crypto.DataLock;
import i2p.tegami.crypto.PrivateFile;
import i2p.tegami.engine.Engine;

/**
 * {@code tegami-mail [--config FILE] [--no-browser]}: Tegami for whoever has
 * no Java I2P router: the mail client, the node and the web interface in a
 * program of the user's own. Started again while it runs, it opens another
 * page of the one that runs.
 */
public final class MailMain {
    static final String VERSION = MailMain.class.getPackage().getImplementationVersion() == null ? "dev"
            : MailMain.class.getPackage().getImplementationVersion();

    private MailMain() {
    }

    public static void main(String[] args) throws Exception {
        Path file = null;
        boolean browser = true;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--config") && i + 1 < args.length) {
                file = Path.of(args[++i]);
            } else if (args[i].equals("--no-browser")) {
                browser = false;
            } else if (args[i].equals("--version")) {
                System.out.println("tegami-mail " + VERSION);
                return;
            } else {
                System.err.println("usage: tegami-mail [--config FILE] [--no-browser] [--version]");
                System.exit(2);
            }
        }
        try {
            run(config(file), browser);
        } catch (IOException e) {
            System.err.println("tegami-mail: " + (e.getMessage() == null ? e : e.getMessage()));
            System.exit(1);
        }
    }

    private static Config config(Path file) throws IOException {
        String os = System.getProperty("os.name");
        Map<String, String> env = System.getenv();
        Path home = Path.of(System.getProperty("user.home"));
        Path data = Config.defaultDataDir(os, env, home);
        if (file != null) {
            return Config.load(file, data);
        }
        Path dflt = Config.defaultFile(os, env, home);
        return Files.exists(dflt) ? Config.load(dflt, data) : Config.parse(new Properties(), dflt, data);
    }

    private static void run(Config config, boolean browser) throws IOException, InterruptedException {
        Path data = config.dataDir().toAbsolutePath();
        Files.createDirectories(data);
        PrivateFile.restrict(data);
        // the I2P library's own files (logs) go there too
        if (System.getProperty("i2p.dir.base") == null) {
            System.setProperty("i2p.dir.base", data.resolve("i2p").toString());
        }
        // a request, or its answer, that takes longer than this many seconds ends
        System.setProperty("sun.net.httpserver.maxReqTime", "120");
        System.setProperty("sun.net.httpserver.maxRspTime", "120");
        Engine engine;
        try {
            engine = new Engine(settings(config, data));
        } catch (DataLock.InUseException e) {
            String page;
            try {
                page = Control.askForPage(data);
            } catch (IOException | IllegalArgumentException noAnswer) {
                throw e;
            }
            System.out.println("tegami-mail is running already.");
            show(page, browser);
            return;
        }
        CountDownLatch stopped = new CountDownLatch(1);
        WebServer web;
        try {
            web = listen(config.webPort(), engine, stopped::countDown);
        } catch (IOException | RuntimeException e) {
            engine.close();
            throw e;
        }
        Thread hook = new Thread(() -> {
            web.close();
            engine.close();
            try {
                Control.delete(data);
            } catch (IOException e) {
                // the next start writes a new one
            }
        }, "Tegami-shutdown");
        Runtime.getRuntime().addShutdownHook(hook);
        web.start();
        Control.write(data, web.port(), web.control());
        System.out.println("tegami-mail " + VERSION + " is running. Mail and keys are in " + data);
        System.out.println("Stop it with Quit on its page, or with Ctrl+C here.");
        show(web.page(), browser);
        stopped.await();
        System.exit(0); // through the hook
    }

    /** On the port given, or by default on one that is free. */
    private static WebServer listen(int port, Engine engine, Runnable quit) throws IOException {
        Door door = new Door(System::currentTimeMillis);
        try {
            return new WebServer(port == 0 ? Config.DEFAULT_WEB_PORT : port, engine, engine.token(), door, quit);
        } catch (BindException e) {
            if (port == 0) {
                return new WebServer(0, engine, engine.token(), door, quit);
            }
            throw new IOException("web.port " + port + " on 127.0.0.1 is in use by another program", e);
        }
    }

    /**
     * The address is written here only if no browser was opened with it: it
     * works once.
     */
    private static void show(String page, boolean browser) {
        if (browser && Browser.open(page)) {
            System.out.println("The page opens in your browser. To open another, start tegami-mail again.");
        } else {
            System.out.println("Open this address in a browser on this computer. It works once, within "
                    + Door.CODE_MILLIS / 60_000 + " minutes;");
            System.out.println("for a new one, start tegami-mail again while this one runs.");
            System.out.println();
            System.out.println("  " + page);
            System.out.println();
        }
    }

    private static Map<String, String> settings(Config c, Path data) throws IOException {
        Path nodes = c.builtinNodes();
        if (nodes == null) {
            nodes = data.resolve("builtin-nodes.txt"); // written anew by every version
            try (InputStream in = MailMain.class.getResourceAsStream("builtin-nodes.txt")) {
                PrivateFile.write(nodes, in.readAllBytes());
            }
        } else if (!Files.isReadable(nodes)) {
            throw new IOException("cannot read builtin.nodes, " + nodes);
        }
        Map<String, String> m = new HashMap<>();
        m.put(Engine.DATA_DIR, data.toString());
        m.put(Engine.BUILTIN_NODES, nodes.toString());
        m.put(Engine.SEND_RATE, Long.toString(c.sendRateKiB() * 1024L));
        m.put(Engine.VERSION, VERSION);
        m.put(Engine.TOKEN_IN_STATUS, "false");
        m.put(Engine.I2CP, c.i2cp());
        c.i2cpOptions().forEach((k, v) -> m.put(Engine.I2CP_OPTION + k, v));
        m.put(Engine.SMTP_PORT, Integer.toString(c.smtpPort()));
        m.put(Engine.IMAP_PORT, Integer.toString(c.imapPort()));
        return m;
    }
}
