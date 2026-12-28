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


package i2p.tegami.plugin.boot;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

import javax.servlet.ReadListener;
import javax.servlet.ServletConfig;
import javax.servlet.ServletContext;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.dht.BuiltinNodes;
import i2p.tegami.protocol.I2PDestination;

/** The plugin as the router gets it: its files, its class loading, its servlet. */
class BootTest {
    @TempDir
    Path tmp;
    Path plugin;

    @BeforeEach
    void unpack() throws IOException {
        plugin = tmp.resolve("plugins/tegami");
        Path zip = Path.of(System.getProperty("tegami.pluginZip"));
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
            for (ZipEntry e; (e = in.getNextEntry()) != null;) {
                Path p = plugin.resolve(e.getName()).normalize();
                assertTrue(p.startsWith(plugin));
                if (e.isDirectory()) {
                    Files.createDirectories(p);
                } else {
                    Files.createDirectories(p.getParent());
                    Files.copy(in, p);
                }
            }
        }
    }

    @Test
    void pluginLayout() throws IOException {
        Properties cfg = new Properties();
        try (InputStream in = Files.newInputStream(plugin.resolve("plugin.config"))) {
            cfg.load(in);
        }
        assertEquals("tegami", cfg.getProperty("name"));
        assertTrue(cfg.getProperty("version").matches("\\d+(\\.\\d+)*"), cfg.getProperty("version"));
        assertFalse(cfg.getProperty("signer").contains("@SIGNER@"));
        assertEquals("/tegami/", cfg.getProperty("consoleLinkURL"));
        assertTrue(cfg.getProperty("updateURL.su3")
                .matches("http://[a-z2-7]{52}\\.b32\\.i2p/tegami/tegami\\.su3"), cfg.getProperty("updateURL.su3"));
        assertTrue(Files.exists(plugin.resolve("LICENSE")));
        // the production list: every line a destination, none twice
        List<I2PDestination> nodes;
        try (Reader r = Files.newBufferedReader(plugin.resolve("builtin-nodes.txt"), StandardCharsets.US_ASCII)) {
            nodes = BuiltinNodes.read(r);
        }
        assertTrue(nodes.size() >= 3, "built-in nodes: " + nodes.size());
        assertEquals(nodes.size(), Set.copyOf(nodes).size(), "no destination twice");

        List<String> jars = new ArrayList<>();
        for (File f : plugin.resolve("lib").toFile().listFiles()) {
            jars.add(f.getName());
        }
        assertTrue(jars.contains("tegami-engine.jar"), jars.toString());
        assertTrue(jars.contains("tegami-core.jar"), jars.toString());
        assertTrue(jars.contains("bcprov-jdk18on.jar"), jars.toString());
        for (String j : jars) {
            assertFalse(j.matches(".*-\\d.*"), "no version in " + j + ": an update would leave the old one");
            assertFalse(j.startsWith("i2p"), "the router provides I2P: " + j);
            assertFalse(j.contains("servlet"), j);
        }
        try (ZipFile engine = new ZipFile(plugin.resolve("lib/tegami-engine.jar").toFile())) {
            assertNotNull(engine.getEntry("i2p/tegami/engine/Engine.class"));
            assertNull(engine.getEntry("i2p/tegami/plugin/boot/BootServlet.class"), "boot classes only in the war");
        }
        // it takes the place of the one of 0.2.x, whose engine must not stay
        try (ZipFile old = new ZipFile(plugin.resolve("lib/tegami-plugin.jar").toFile())) {
            assertTrue(old.stream().noneMatch(e -> e.getName().endsWith(".class")));
        }
        try (ZipFile war = new ZipFile(plugin.resolve("console/webapps/tegami.war").toFile())) {
            for (String n : new String[] {"WEB-INF/web.xml", "index.html", "app.js", "lang.js", "lang/languages.json",
                "lang/en.json", "lang/ja.json", "style.css", "icon.svg",
                "WEB-INF/classes/i2p/tegami/plugin/boot/BootServlet.class",
                "WEB-INF/classes/i2p/tegami/plugin/boot/BootListener.class",
                "WEB-INF/classes/i2p/tegami/plugin/boot/EngineLoader.class"}) {
                assertNotNull(war.getEntry(n), n);
            }
            assertNull(war.getEntry("WEB-INF/classes/i2p/tegami/engine/Engine.class"));
            assertNull(war.getEntry("WEB-INF/lib/"), "no jars in the war");
        }
    }

    private URL[] libJars() throws IOException {
        List<URL> urls = new ArrayList<>();
        for (File f : plugin.resolve("lib").toFile().listFiles()) {
            urls.add(f.toURI().toURL());
        }
        return urls.toArray(new URL[0]);
    }

    /**
     * The parent here has BouncyCastle and Tegami too, as the router has part
     * of BouncyCastle: the engine must still get its own.
     */
    @Test
    void engineClassesComeFromLib() throws Exception {
        ClassLoader parent = BootTest.class.getClassLoader();
        try (EngineLoader l = new EngineLoader(libJars(), parent)) {
            assertSame(l, l.loadClass("i2p.tegami.engine.Engine").getClassLoader());
            assertSame(l, l.loadClass("i2p.tegami.core.MailClient").getClassLoader());
            assertSame(l, l.loadClass("org.bouncycastle.util.Arrays").getClassLoader());
            assertNotSame(l, l.loadClass("net.i2p.I2PAppContext").getClassLoader(), "I2P from the router");
            assertNotSame(l, l.loadClass("javax.servlet.Servlet").getClassLoader());
            assertSame(Function.class, l.loadClass("java.util.function.Function"));
            assertSame(BootListener.class, l.loadClass("i2p.tegami.plugin.boot.BootListener"),
                    "boot stays the webapp's");
            assertTrue(l.getResource("org/bouncycastle/util/Arrays.class").toString().contains("bcprov-jdk18on.jar"));
        }
    }

    @Test
    void startsAndStopsTheEngine() throws Exception {
        Path data = tmp.resolve("tegami");
        BootListener.Handle h = BootListener.start(plugin.toFile(), data.toFile(), 16 * 1024,
                Map.of("smtp.port", "0", "imap.port", "0"));
        File runDir = h.runDir;
        try {
            assertSame(h.loader, h.engine.getClass().getClassLoader());
            // the engine runs from copies, so that the router can delete or replace lib/ (Windows)
            for (URL u : h.loader.getURLs()) {
                assertTrue(u.getPath().contains("/lib-run/run-"), u.toString());
            }
            assertTrue(runDir.toPath().startsWith(data.resolve("lib-run")), runDir.toString());
            Object[] r = h.api.apply(new Object[] {"GET", "/status", null, null, null});
            assertEquals(200, r[0]);
            String json = new String((byte[]) r[2], StandardCharsets.UTF_8);
            assertTrue(json.contains("\"sendRate\":16384"), json);
            assertTrue(json.contains("\"initialized\":false"), json);
            assertTrue(json.matches("(?s).*\"version\":\"\\d+(\\.\\d+)*\".*"), "the plugin's version, shown in the settings: " + json);
            Object[] denied = h.api.apply(new Object[] {"POST", "/setup", null, "{}".getBytes(), null});
            assertEquals(403, denied[0]);
        } finally {
            BootListener.stop(h, null);
        }
        assertFalse(runDir.exists(), "the copies are deleted when the engine stops");
    }

    @Test
    void aStartDeletesTheCopiesOfEarlierRuns() throws Exception {
        Path base = tmp.resolve("lib-run");
        Path left = base.resolve("run-old");
        Files.createDirectories(left);
        Files.writeString(left.resolve("x.jar"), "left by a run whose copies could not be deleted");
        File[] jars = plugin.resolve("lib").toFile().listFiles((d, n) -> n.endsWith(".jar"));
        File dir = BootListener.copyJars(jars, base.toFile());
        assertFalse(Files.exists(left));
        assertEquals(jars.length, dir.listFiles().length);
    }

    @Test
    void halfTheRoutersBandwidth() {
        assertEquals(30 * 1024, BootListener.sendRate(net.i2p.I2PAppContext.getGlobalContext()));
    }

    // ---- the servlet, with a stand-in container

    final Map<String, Object> attributes = new HashMap<>();
    final Map<String, String> headers = new HashMap<>();
    int status = 200;
    String contentType;
    final ByteArrayOutputStream out = new ByteArrayOutputStream();

    BootServlet servlet() throws Exception {
        Path webapp = Path.of("../tegami-engine/src/web");
        ServletContext sc = proxy(ServletContext.class, (name, args) -> switch (name) {
            case "getAttribute" -> attributes.get((String) args[0]);
            case "getResourceAsStream" -> {
                Path p = webapp.resolve(((String) args[0]).substring(1));
                try {
                    yield Files.exists(p) ? Files.newInputStream(p) : null;
                } catch (IOException e) {
                    throw new AssertionError(e);
                }
            }
            default -> null;
        });
        ServletConfig cfg = proxy(ServletConfig.class, (name, args) -> switch (name) {
            case "getServletContext" -> sc;
            case "getServletName" -> "tegami";
            case "getInitParameterNames" -> java.util.Collections.emptyEnumeration();
            default -> null;
        });
        BootServlet s = new BootServlet();
        s.init(cfg);
        return s;
    }

    void request(BootServlet s, String method, String pathInfo, String query, String type, byte[] body,
            Map<String, String> reqHeaders) throws Exception {
        ByteArrayInputStream in = new ByteArrayInputStream(body == null ? new byte[0] : body);
        ServletInputStream sin = new ServletInputStream() {
            @Override
            public int read() {
                return in.read();
            }

            @Override
            public boolean isFinished() {
                return in.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener l) {
            }
        };
        ServletOutputStream sout = new ServletOutputStream() {
            @Override
            public void write(int b) {
                out.write(b);
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setWriteListener(WriteListener l) {
            }
        };
        HttpServletRequest req = proxy(HttpServletRequest.class, (name, args) -> switch (name) {
            case "getMethod" -> method;
            case "getPathInfo" -> pathInfo;
            case "getQueryString" -> query;
            case "getContentType" -> type;
            case "getContentLengthLong" -> (long) (body == null ? -1 : body.length);
            case "getContentLength" -> body == null ? -1 : body.length;
            case "getInputStream" -> sin;
            case "getHeader" -> reqHeaders.get((String) args[0]);
            case "getProtocol" -> "HTTP/1.1";
            default -> null;
        });
        HttpServletResponse resp = proxy(HttpServletResponse.class, (name, args) -> {
            switch (name) {
                case "setHeader" -> headers.put((String) args[0], (String) args[1]);
                case "setStatus", "sendError" -> status = (Integer) args[0];
                case "setContentType" -> contentType = (String) args[0];
                case "getOutputStream" -> {
                    return sout;
                }
                default -> {
                }
            }
            return null;
        });
        s.service(req, resp);
    }

    interface Handler {
        Object call(String name, Object[] args);
    }

    @SuppressWarnings("unchecked")
    static <T> T proxy(Class<T> type, Handler h) {
        return (T) Proxy.newProxyInstance(BootTest.class.getClassLoader(), new Class<?>[] {type},
                (p, m, args) -> {
                    Object r = h.call(m.getName(), args == null ? new Object[0] : args);
                    if (r == null && m.getReturnType().isPrimitive()) {
                        Class<?> t = m.getReturnType();
                        if (t == boolean.class) {
                            return false;
                        }
                        if (t == int.class) {
                            return 0;
                        }
                        if (t == long.class) {
                            return 0L;
                        }
                    }
                    return r;
                });
    }

    @Test
    void servesThePagesWithSafeHeaders() throws Exception {
        BootServlet s = servlet();
        request(s, "GET", "/", null, null, null, Map.of());
        assertEquals(200, status);
        assertEquals("text/html; charset=UTF-8", contentType);
        assertTrue(out.toString(StandardCharsets.UTF_8).contains("<title>Tegami</title>"));
        assertTrue(headers.get("Content-Security-Policy").contains("script-src 'self'"));
        assertEquals("nosniff", headers.get("X-Content-Type-Options"));
        assertEquals("SAMEORIGIN", headers.get("X-Frame-Options"));
        request(s, "GET", "/lang/ja.json", null, null, null, Map.of());
        assertEquals(200, status);
        assertEquals("application/json; charset=UTF-8", contentType);
        for (String p : List.of("/WEB-INF/web.xml", "/lang/", "/lang/xx.json", "/lang/../app.js", "/lang/ja.json/")) {
            request(s, "GET", p, null, null, null, Map.of());
            assertEquals(404, status, p);
        }
        request(s, "GET", "/../plugin.config", null, null, null, Map.of());
        assertEquals(404, status);
        request(s, "POST", "/index.html", null, null, null, Map.of());
        assertEquals(405, status);
    }

    @Test
    void passesTheApiToTheEngine() throws Exception {
        BootServlet s = servlet();
        request(s, "GET", "/api/status", null, null, null, Map.of());
        assertEquals(503, status, "no engine");

        List<Object[]> seen = new ArrayList<>();
        Function<Object[], Object[]> api = r -> {
            seen.add(r);
            if ("CHECK".equals(r[0])) {
                return "tok".equals(r[4]) ? new Object[] {200, "application/json", "{}".getBytes(), null}
                        : new Object[] {403, "application/json", "{\"error\":\"token\"}".getBytes(), null};
            }
            return new Object[] {201, "application/octet-stream", new byte[] {1, 2, 3}, "日本 \"x\".txt"};
        };
        attributes.put(BootListener.ENGINE, new BootListener.Handle(api, () -> { }, null, null));
        request(s, "POST", "/api/send", "a=1", "text/plain", "{}".getBytes(), Map.of());
        assertEquals(415, status, "JSON only, so a plain form cannot post");
        assertTrue(seen.isEmpty());
        request(s, "PUT", "/api/send", null, "application/json", "{}".getBytes(), Map.of());
        assertEquals(405, status);

        out.reset();
        request(s, "POST", "/api/send", "a=1", "application/json", "{\"x\":1}".getBytes(),
                Map.of("X-Tegami-Token", "wrong"));
        assertEquals(403, status, "a wrong token is refused before the body is read");
        assertEquals(1, seen.size());
        seen.clear();

        out.reset();
        request(s, "POST", "/api/send", "a=1", "application/json", "{\"x\":1}".getBytes(),
                Map.of("X-Tegami-Token", "tok"));
        assertEquals(201, status);
        assertEquals("CHECK", seen.get(0)[0]);
        Object[] r = seen.get(1);
        assertEquals("POST", r[0]);
        assertEquals("/send", r[1]);
        assertEquals("a=1", r[2]);
        assertArrayEquals("{\"x\":1}".getBytes(), (byte[]) r[3]);
        assertEquals("tok", r[4]);
        assertArrayEquals(new byte[] {1, 2, 3}, out.toByteArray());
        assertEquals("no-store", headers.get("Cache-Control"));
        String cd = headers.get("Content-Disposition");
        assertTrue(cd.startsWith("attachment; filename=\"____x_.txt\"; filename*=UTF-8''"), cd);
        assertFalse(cd.substring(cd.indexOf("*=")).contains("\""), cd);
    }

    @Test
    void passesFilesWithoutReadingThemIntoMemory() throws Exception {
        BootServlet s = servlet();
        Path made = Files.createTempFile("backup", ".tmp");
        Files.write(made, new byte[] {1, 2, 3});
        List<Object> bodies = new ArrayList<>();
        Function<Object[], Object[]> api = r -> {
            if ("CHECK".equals(r[0])) {
                return new Object[] {"tok".equals(r[4]) ? 200 : 403, "application/json", "{}".getBytes(), null};
            }
            bodies.add(r[3]);
            return new Object[] {200, "application/octet-stream", made, "x.tgbk"};
        };
        attributes.put(BootListener.ENGINE, new BootListener.Handle(api, () -> { }, null, null));
        String bytes = "application/octet-stream";
        request(s, "POST", "/api/restore/file", null, bytes, new byte[5], Map.of("X-Tegami-Token", "wrong"));
        assertEquals(403, status);
        request(s, "POST", "/api/restore/file", null, "application/json", new byte[5], Map.of("X-Tegami-Token", "tok"));
        assertEquals(415, status);
        request(s, "POST", "/api/restore", null, bytes, new byte[5], Map.of("X-Tegami-Token", "tok"));
        assertEquals(415, status);
        assertTrue(bodies.isEmpty());
        out.reset();
        request(s, "POST", "/api/restore/file", null, bytes, new byte[5], Map.of("X-Tegami-Token", "tok"));
        assertEquals(200, status);
        assertTrue(bodies.get(0) instanceof java.io.InputStream);
        assertArrayEquals(new byte[] {1, 2, 3}, out.toByteArray());
        assertTrue(Files.notExists(made), "deleted once it is sent");
    }
}
