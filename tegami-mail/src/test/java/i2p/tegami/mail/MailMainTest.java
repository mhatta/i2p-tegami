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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.client.Json;

/** The program as it is started, without a router. */
class MailMainTest {
    private static final Pattern PAGE = Pattern.compile("(http://127\\.0\\.0\\.1:\\d+/)#open=([0-9a-f]{32})");

    @TempDir
    Path tmp;
    final List<Process> started = new ArrayList<>();

    @AfterEach
    void stop() throws Exception {
        for (Process p : started) {
            p.destroyForcibly().waitFor();
        }
    }

    private Process start(Path out) throws Exception {
        Process p = new ProcessBuilder(System.getProperty("java.home") + File.separator + "bin" + File.separator + "java",
                "-cp", System.getProperty("java.class.path"), MailMain.class.getName(), "--no-browser",
                "--config", tmp.resolve("tegami-mail.conf").toString())
                .redirectErrorStream(true).redirectOutput(out.toFile()).start();
        started.add(p);
        return p;
    }

    private static Matcher page(Path out) throws Exception {
        for (int i = 0; i < 600; i++) {
            Matcher m = PAGE.matcher(Files.readString(out));
            if (m.find()) {
                return m;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("no page: " + Files.readString(out));
    }

    private static Map<String, Object> call(String url, String method, String token, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) URI.create(url).toURL().openConnection();
        c.setRequestMethod(method);
        if (token != null) {
            c.setRequestProperty("X-Tegami-Token", token);
        }
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
        }
        try (InputStream in = c.getResponseCode() < 400 ? c.getInputStream() : c.getErrorStream()) {
            return Json.object(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void startsOpensAnotherPageAndQuits() throws Exception {
        // port 1 has no router
        Files.writeString(tmp.resolve("tegami-mail.conf"),
                "data.dir = data\ni2cp = 127.0.0.1:1\nsmtp.port = 0\nimap.port = 0\n");
        Path out = tmp.resolve("first.txt");
        Process first = start(out);
        Matcher m = page(out);
        String api = m.group(1) + "api";
        String token = (String) call(api + "/enter", "POST", null, "{\"code\":\"" + m.group(2) + "\"}").get("token");
        Map<String, Object> status = call(api + "/status", "GET", token, null);
        assertTrue(status.containsKey("mail"), status.toString());
        assertFalse(status.containsKey("token"), "the engine's token stays inside");
        assertFalse(call(api + "/status", "GET", null, null).containsKey("mail"));
        call(api + "/setup", "POST", token, "{\"password\":\"correct horse\"}");
        assertEquals(30, ((Number) call(api + "/settings", "GET", token, null).get("autoLockMinutes")).intValue());

        Path out2 = tmp.resolve("second.txt");
        Process second = start(out2);
        assertTrue(second.waitFor(60, TimeUnit.SECONDS));
        assertEquals(0, second.exitValue(), Files.readString(out2));
        Matcher m2 = page(out2);
        assertEquals(m.group(1), m2.group(1));
        assertTrue(first.isAlive());
        String token2 = (String) call(api + "/enter", "POST", null, "{\"code\":\"" + m2.group(2) + "\"}").get("token");
        assertFalse(call(api + "/status", "GET", token, null).containsKey("mail"), "the first page is closed");

        assertEquals(true, call(api + "/quit", "POST", token2, "{}").get("ok"));
        assertTrue(first.waitFor(60, TimeUnit.SECONDS));
        assertEquals(0, first.exitValue(), Files.readString(out));
        assertFalse(Files.exists(tmp.resolve("data/control")));

        // the directory is free again, and the mail still there
        Path out3 = tmp.resolve("third.txt");
        start(out3);
        Matcher m3 = page(out3);
        String api3 = m3.group(1) + "api";
        String token3 = (String) call(api3 + "/enter", "POST", null, "{\"code\":\"" + m3.group(2) + "\"}").get("token");
        assertTrue(call(api3 + "/status", "GET", token3, null).get("mail").toString().contains("initialized=true"));
    }

    @Test
    void saysWhatIsWrongWithTheConfiguration() throws Exception {
        Files.writeString(tmp.resolve("tegami-mail.conf"), "web.host = 0.0.0.0\n");
        Path out = tmp.resolve("out.txt");
        Process p = start(out);
        assertTrue(p.waitFor(60, TimeUnit.SECONDS));
        assertEquals(1, p.exitValue());
        assertTrue(Files.readString(out).contains("unknown setting: web.host"), Files.readString(out));
    }
}
