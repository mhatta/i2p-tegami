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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What other users, programs and sites can and cannot do, over real connections. */
class WebServerTest {
    record Answer(int status, String head, String body) {
    }

    final List<Object[]> seen = Collections.synchronizedList(new ArrayList<>());
    final CountDownLatch quit = new CountDownLatch(1);
    WebServer web;
    private java.nio.file.Path made;
    private int uploaded = -1;

    @BeforeEach
    void start() throws IOException {
        web = new WebServer(0, r -> {
            seen.add(r);
            if (r[1].equals("/backup")) {
                return new Object[] {200, "application/octet-stream", made, "x.tgbk"};
            }
            if (r[3] instanceof java.io.InputStream in) {
                try {
                    uploaded = in.readAllBytes().length;
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }
            return new Object[] {200, "application/octet-stream", "secret".getBytes(StandardCharsets.UTF_8),
                r[1].equals("/attachment") ? "日本 \"x\".txt" : null};
        }, "engine-token", new Door(System::currentTimeMillis), quit::countDown);
        web.start();
    }

    @AfterEach
    void stop() {
        web.close();
    }

    Answer raw(String request) throws IOException {
        try (Socket s = new Socket("127.0.0.1", web.port())) {
            s.setSoTimeout(20_000);
            s.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
            String all = new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int end = all.indexOf("\r\n\r\n");
            return new Answer(Integer.parseInt(all.split(" ")[1]), all.substring(0, end), all.substring(end + 4));
        }
    }

    Answer request(String method, String path, String body, String... headers) throws IOException {
        StringBuilder b = new StringBuilder(method + " " + path + " HTTP/1.1\r\nConnection: close\r\n");
        boolean host = false;
        for (String h : headers) {
            b.append(h).append("\r\n");
            host |= h.startsWith("Host:");
        }
        if (!host) {
            b.append("Host: 127.0.0.1:").append(web.port()).append("\r\n");
        }
        if (body != null) {
            b.append("Content-Length: ").append(body.getBytes(StandardCharsets.UTF_8).length).append("\r\n");
        }
        return raw(b.append("\r\n").append(body == null ? "" : body).toString());
    }

    static final String JSON = "Content-Type: application/json";

    /** Opens a page as the browser does; its token header. */
    String enter() throws IOException {
        Answer a = request("POST", "/api/enter", "{\"code\":\"" + code() + "\"}", JSON);
        assertEquals(200, a.status());
        return "X-Tegami-Token: " + a.body().replaceAll(".*\"token\":\"([0-9a-f]{32})\".*", "$1");
    }

    private String code() {
        return web.page().replaceAll(".*#open=", "");
    }

    @Test
    void thePagesAreNoSecretButCannotBeFramed() throws IOException {
        for (String p : List.of("/", "/index.html", "/app.js", "/lang.js", "/style.css", "/icon.svg",
                "/lang/languages.json", "/lang/en.json", "/lang/ja.json")) {
            Answer a = request("GET", p, null);
            assertEquals(200, a.status(), p);
            assertTrue(a.head().contains("frame-ancestors 'none'"), a.head());
            assertTrue(a.head().toLowerCase().contains("x-frame-options: deny"), a.head());
        }
        for (String p : List.of("/WEB-INF/web.xml", "/../control", "/%2e%2e/control", "/x", "/lang/", "/lang/xx.json")) {
            assertEquals(404, request("GET", p, null).status(), p);
        }
        assertEquals(405, request("POST", "/", "{}", JSON).status());
    }

    @Test
    void filesOfAnyLengthGoThrough() throws IOException {
        String token = enter();
        made = java.nio.file.Files.createTempFile("backup", ".tmp");
        java.nio.file.Files.writeString(made, "x".repeat(300_000));
        Answer a = request("POST", "/api/backup", "{}", JSON, token);
        assertEquals("x".repeat(300_000), a.body());
        assertTrue(a.head().contains("filename=\"x.tgbk\""), a.head());
        assertTrue(java.nio.file.Files.notExists(made), "deleted once it is sent");

        String bytes = "Content-Type: application/octet-stream";
        assertEquals(403, request("POST", "/api/restore/file", "x", bytes).status());
        assertEquals(415, request("POST", "/api/restore/file", "{}", JSON, token).status());
        assertEquals(415, request("POST", "/api/restore", "x", bytes, token).status());
        assertEquals(-1, uploaded);
        assertEquals(200, request("POST", "/api/restore/file", "x".repeat(300_000), bytes, token).status());
        assertEquals(300_000, uploaded);
    }

    @Test
    void nothingWithoutTheToken() throws IOException {
        for (String[] r : new String[][] {{"GET", "/api/status"}, {"GET", "/api/messages"}, {"POST", "/api/unlock"},
                {"POST", "/api/quit"}}) {
            String body = r[0].equals("POST") ? "{}" : null;
            for (String token : List.of("X-Other: 1", "X-Tegami-Token:", "X-Tegami-Token: engine-token",
                    "X-Tegami-Token: " + "0".repeat(32))) {
                Answer a = request(r[0], r[1], body, JSON, token);
                assertEquals(403, a.status(), r[1] + " " + token);
                assertFalse(a.body().contains("secret"));
            }
        }
        assertTrue(seen.isEmpty(), "the engine was not asked");
        assertEquals(1, quit.getCount());
    }

    @Test
    void aPageThatWasOpenedReachesTheEngine() throws IOException {
        String token = enter();
        assertEquals("secret", request("GET", "/api/status?background=1", null, token).body());
        assertArrayEquals(new Object[] {"GET", "/status", "background=1", null, "engine-token"}, seen.get(0));
        assertEquals(200, request("POST", "/api/send", "{\"text\":\"手紙\"}", JSON, token).status());
        assertEquals("{\"text\":\"手紙\"}", new String((byte[]) seen.get(1)[3], StandardCharsets.UTF_8));
        String head = request("GET", "/api/attachment", null, token).head();
        assertTrue(head.contains("filename=\"____x_.txt\"; filename*=UTF-8''%E6%97%A5"), head);
        // a form of another site, had it the token
        assertEquals(415, request("POST", "/api/send", "{}", "Content-Type: text/plain", token).status());
        assertEquals(405, request("PUT", "/api/send", "{}", JSON, token).status());
    }

    @Test
    void aCodeSeenOnTheCommandLineIsWorthNothing() throws IOException {
        String body = "{\"code\":\"" + code() + "\"}";
        assertEquals(200, request("POST", "/api/enter", body, JSON).status());
        assertEquals(403, request("POST", "/api/enter", body, JSON).status());
        for (String bad : List.of("", "x", "[]", "{}", "{\"code\":null}", "{\"code\":1}", "{\"code\":\"" + "a".repeat(5000) + "\"}")) {
            assertEquals(403, request("POST", "/api/enter", bad, JSON).status(), bad);
        }
    }

    @Test
    void otherNamesForThisComputerAreRefused() throws IOException {
        String token = enter();
        for (String host : List.of("evil.example", "evil.example:" + web.port(), "127.0.0.1.evil.example", "localhost.evil.example",
                "127.0.0.1@evil.example", "[::1].evil.example", "10.0.0.1", "")) {
            assertEquals(421, request("GET", "/api/status", null, token, "Host: " + host).status(), host);
            assertEquals(421, request("GET", "/", null, "Host: " + host).status(), host);
        }
        // later versions of the JDK refuse two by themselves, with 400
        assertTrue(List.of(400, 421).contains(request("GET", "/", null, "Host: localhost", "Host: evil.example").status()));
        assertTrue(seen.isEmpty());
        for (String host : List.of("127.0.0.1", "localhost:7674", "LOCALHOST", "[::1]:9000")) {
            assertEquals(200, request("GET", "/api/status", null, token, "Host: " + host).status(), host);
        }
    }

    @Test
    void listensOnThisComputerOnly() throws IOException {
        for (NetworkInterface i : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            for (InetAddress a : Collections.list(i.getInetAddresses())) {
                if (a.isLoopbackAddress()) {
                    continue;
                }
                try (Socket s = new Socket()) {
                    s.connect(new java.net.InetSocketAddress(a, web.port()), 2_000);
                    throw new AssertionError("reached on " + a);
                } catch (IOException e) {
                    // as it should be
                }
            }
        }
    }

    @Test
    void anotherProgramOfTheUserOpensAPage(@TempDir Path data) throws IOException {
        assertEquals(403, request("POST", "/open", "", "X-Tegami-Control: x").status());
        assertEquals(403, request("POST", "/open", "").status());
        assertEquals(405, request("GET", "/open", null, "X-Tegami-Control: " + web.control()).status());
        Control.write(data, web.port(), web.control());
        if (data.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(
                    Files.getPosixFilePermissions(data.resolve("control"))));
        }
        String page = Control.askForPage(data);
        assertTrue(page.matches("http://127\\.0\\.0\\.1:" + web.port() + "/#open=[0-9a-f]{32}"), page);
        assertEquals(200, request("POST", "/api/enter", "{\"code\":\"" + page.replaceAll(".*=", "") + "\"}", JSON).status());
    }

    @Test
    void quits() throws Exception {
        assertEquals(200, request("POST", "/api/quit", "{}", JSON, enter()).status());
        assertTrue(quit.await(5, TimeUnit.SECONDS));
    }
}
