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
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

import i2p.tegami.transport.i2cp.I2cpConfig;

/**
 * The configuration file, a Java properties file. It need not exist, and
 * every line may be left out. Relative paths are taken from its directory.
 *
 * <pre>
 * i2cp = 127.0.0.1:7654
 * i2cp.option.inbound.length = 3     (any I2CP session option, passed through)
 * data.dir = ...                     (see {@link #defaultDataDir})
 * builtin.nodes = builtin-nodes.txt  (instead of the program's own list)
 * web.port = 7674                    (always 127.0.0.1)
 * smtp.port = 2525                   (0 = off; always 127.0.0.1)
 * imap.port = 1143
 * send.rate = 0                      (KiB/s of outgoing datagrams; 0 = no limit)
 * </pre>
 *
 * @param webPort 0 if none was given: {@link #DEFAULT_WEB_PORT}, or any other if that is taken
 * @param builtinNodes {@code null} for the program's own list
 */
record Config(String i2cp, Map<String, String> i2cpOptions, Path dataDir, Path builtinNodes, int webPort,
        int smtpPort, int imapPort, int sendRateKiB) {
    static final String OPTION_PREFIX = "i2cp.option.";
    /** In the range I2P keeps for plugins, next to tegami-node's 7673. */
    static final int DEFAULT_WEB_PORT = 7674;

    static Path defaultDataDir(String os, Map<String, String> env, Path home) {
        String o = os.toLowerCase(Locale.ROOT);
        if (o.startsWith("windows")) {
            String local = env.get("LOCALAPPDATA");
            return (local == null ? home.resolve("AppData").resolve("Local") : Path.of(local)).resolve("Tegami");
        }
        if (o.startsWith("mac")) {
            return home.resolve("Library").resolve("Application Support").resolve("Tegami");
        }
        return xdg(env.get("XDG_DATA_HOME"), home.resolve(".local").resolve("share")).resolve("tegami");
    }

    static Path defaultFile(String os, Map<String, String> env, Path home) {
        String o = os.toLowerCase(Locale.ROOT);
        return o.startsWith("windows") || o.startsWith("mac")
                ? defaultDataDir(os, env, home).resolve("tegami-mail.conf")
                : xdg(env.get("XDG_CONFIG_HOME"), home.resolve(".config")).resolve("tegami-mail.conf");
    }

    /** The XDG specification wants relative paths ignored. */
    private static Path xdg(String set, Path otherwise) {
        return set != null && Path.of(set).isAbsolute() ? Path.of(set) : otherwise;
    }

    static Config load(Path file, Path defaultDataDir) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            p.load(r);
        } catch (IllegalArgumentException e) {
            throw new IOException(file + ": " + e.getMessage(), e);
        }
        try {
            return parse(p, file.toAbsolutePath().getParent(), defaultDataDir);
        } catch (IllegalArgumentException e) {
            throw new IOException(file + ": " + e.getMessage(), e);
        }
    }

    static Config parse(Properties p, Path base, Path defaultDataDir) {
        String i2cp = "127.0.0.1:7654";
        Map<String, String> options = new LinkedHashMap<>();
        // the router lists the tunnels under this name, apart from the plugin's and the node's
        options.put("inbound.nickname", "Tegami-mail");
        options.put("outbound.nickname", "Tegami-mail");
        Path data = defaultDataDir;
        Path builtins = null;
        int web = 0;
        int smtp = 2525;
        int imap = 1143;
        int rate = 0;
        for (String k : p.stringPropertyNames()) {
            String v = p.getProperty(k).strip();
            switch (k) {
                case "i2cp" -> {
                    I2cpConfig.parse(v); // refuses what is wrong
                    i2cp = v;
                }
                case "data.dir" -> data = base.resolve(v);
                case "builtin.nodes" -> builtins = base.resolve(v);
                case "web.port" -> web = number(k, v, 1, 65535);
                case "smtp.port" -> smtp = number(k, v, 0, 65535);
                case "imap.port" -> imap = number(k, v, 0, 65535);
                case "send.rate" -> rate = number(k, v, 0, 1 << 20);
                default -> {
                    if (!k.startsWith(OPTION_PREFIX)) {
                        throw new IllegalArgumentException("unknown setting: " + k);
                    }
                    options.put(k.substring(OPTION_PREFIX.length()), v);
                }
            }
        }
        return new Config(i2cp, options, data, builtins, web, smtp, imap, rate);
    }

    private static int number(String key, String value, int min, int max) {
        int n;
        try {
            n = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            n = -1;
        }
        if (n < min || n > max) {
            throw new IllegalArgumentException(key + " is a number from " + min + " to " + max + ", not " + value);
        }
        return n;
    }
}
