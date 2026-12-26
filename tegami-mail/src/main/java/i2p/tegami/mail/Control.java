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
import java.io.Reader;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import i2p.tegami.client.Json;
import i2p.tegami.crypto.PrivateFile;

/**
 * How a second {@code tegami-mail} finds the one that runs, to open a page of
 * it: the port and a key, in the file {@code control} of the data directory,
 * which only the user can read.
 */
final class Control {
    private Control() {
    }

    static void write(Path dataDir, int port, String key) throws IOException {
        PrivateFile.write(dataDir.resolve("control"),
                ("port=" + port + "\nkey=" + key + "\n").getBytes(StandardCharsets.US_ASCII));
    }

    static void delete(Path dataDir) throws IOException {
        Files.deleteIfExists(dataDir.resolve("control"));
    }

    /** The address of a new page of the program that runs on this data directory. */
    static String askForPage(Path dataDir) throws IOException {
        Properties p = new Properties();
        try (Reader r = new StringReader(Files.readString(dataDir.resolve("control")))) {
            p.load(r);
        }
        String base = "http://127.0.0.1:" + Integer.parseInt(p.getProperty("port", "0")) + "/";
        URI uri = URI.create(base + "open");
        HttpURLConnection c = (HttpURLConnection) uri.toURL().openConnection(Proxy.NO_PROXY);
        try {
            c.setConnectTimeout(5_000);
            c.setReadTimeout(5_000);
            c.setRequestMethod("POST");
            c.setRequestProperty(WebServer.CONTROL_HEADER, p.getProperty("key", ""));
            c.setDoOutput(true);
            c.getOutputStream().close();
            if (c.getResponseCode() != 200) {
                throw new IOException("the other tegami-mail answered " + c.getResponseCode());
            }
            try (InputStream in = c.getInputStream()) {
                Object page = Json.object(new String(in.readNBytes(4096), StandardCharsets.UTF_8)).get("page");
                // it goes on a command line: nothing else than what it should be
                if (page instanceof String s && s.startsWith(base) && s.substring(base.length()).matches("#open=[0-9a-f]{32}")) {
                    return s;
                }
                throw new IOException("the other tegami-mail did not answer as one");
            }
        } catch (Json.ParseException e) {
            throw new IOException("the other tegami-mail did not answer as one", e);
        } finally {
            c.disconnect();
        }
    }
}
