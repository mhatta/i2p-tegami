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
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import i2p.tegami.client.Json;
import i2p.tegami.engine.Engine;

/**
 * The web interface on 127.0.0.1, and nowhere else.
 *
 * <pre>
 * GET  /, /app.js, ...       the pages, which hold nothing secret
 * POST /api/enter {code}     the token for a code (see {@link Door})
 * POST /api/quit             stops the program
 *      /api/...              the engine's API; everything needs the token in X-Tegami-Token
 * POST /open                 the address of a new page, for another tegami-mail of the same user,
 *                            which shows the key from the control file (see {@link Control})
 * </pre>
 */
final class WebServer implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(WebServer.class.getName());
    static final int MAX_BODY = 40 * 1024 * 1024;
    private static final int MAX_SMALL_BODY = 1024;
    static final String CONTROL_HEADER = "X-Tegami-Control";
    static final String CSP = "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data: blob:; media-src blob:;"
            + " connect-src 'self'; form-action 'none'; frame-ancestors 'none'; base-uri 'none'";
    private static final String JSON = "application/json; charset=UTF-8";
    private static final String BYTES = "application/octet-stream";
    /** What a browser on this computer, or at the other end of an SSH tunnel, writes as the host. */
    private static final Pattern LOCAL = Pattern.compile("(127\\.0\\.0\\.1|localhost|\\[::1])(:\\d{1,5})?",
            Pattern.CASE_INSENSITIVE);
    private static final List<String> FILES = List.of("index.html", "app.js", "lang.js", "style.css", "icon.svg");
    /** Names the languages of the page; the texts of each are in the file beside it that is called after its code. */
    private static final String LANGUAGES = "lang/languages.json";
    private static final Map<String, String> TYPES = Map.of(
            "html", "text/html; charset=UTF-8",
            "js", "text/javascript; charset=UTF-8",
            "json", JSON,
            "css", "text/css; charset=UTF-8",
            "svg", "image/svg+xml");

    private final HttpServer server;
    private final ExecutorService threads = Executors.newFixedThreadPool(16, r -> {
        Thread t = new Thread(r, "Tegami-web");
        t.setDaemon(true);
        return t;
    });
    private final Function<Object[], Object[]> engine;
    private final String engineToken;
    private final Runnable quit;
    private final Map<String, byte[]> files = new HashMap<>();
    private final String control;
    final Door door;

    /** @param port 0 for any free one */
    WebServer(int port, Function<Object[], Object[]> engine, String engineToken, Door door, Runnable quit)
            throws IOException {
        this.engine = engine;
        this.engineToken = engineToken;
        this.door = door;
        this.quit = quit;
        this.control = door.secret();
        FILES.forEach(this::load);
        load(LANGUAGES);
        try {
            Json.object(new String(files.get(LANGUAGES), StandardCharsets.UTF_8)).keySet()
                    .forEach(code -> load("lang/" + code + ".json"));
        } catch (Json.ParseException e) {
            throw new IOException(LANGUAGES, e);
        }
        // not getLoopbackAddress, which can be ::1
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 50);
        server.setExecutor(threads);
        server.createContext("/", x -> {
            try (x) {
                answer(x);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "cannot answer " + x.getRequestMethod() + " " + x.getRequestURI().getPath(), e);
            }
        });
    }

    private void load(String file) {
        try (InputStream in = WebServer.class.getResourceAsStream("web/" + file)) {
            files.put(file, in.readAllBytes());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    void start() {
        server.start();
    }

    int port() {
        return server.getAddress().getPort();
    }

    /** What another tegami-mail of the same user shows to have a page opened. */
    String control() {
        return control;
    }

    /** The address of a new page; good for one time. */
    String page() {
        return "http://127.0.0.1:" + port() + "/#open=" + door.code();
    }

    private void answer(HttpExchange x) throws IOException {
        Headers h = x.getResponseHeaders();
        h.set("X-Content-Type-Options", "nosniff");
        h.set("X-Frame-Options", "DENY");
        h.set("Referrer-Policy", "no-referrer");
        h.set("Cross-Origin-Resource-Policy", "same-origin");
        h.set("Cross-Origin-Opener-Policy", "same-origin");
        h.set("Content-Security-Policy", CSP);
        h.set("Cache-Control", "no-store");
        String method = x.getRequestMethod();
        String path = x.getRequestURI().getPath();
        List<String> hosts = x.getRequestHeaders().get("Host");
        if (hosts == null || hosts.size() != 1 || !LOCAL.matcher(hosts.get(0).strip()).matches()) {
            // a site whose name was pointed at 127.0.0.1 (DNS rebinding) sends its own name
            error(x, 421, "use 127.0.0.1 or localhost");
        } else if (path.equals("/open")) {
            open(x, method);
        } else if (path.startsWith("/api/")) {
            api(x, method, path.substring(4));
        } else {
            file(x, method, path.equals("/") ? "index.html" : path.substring(1));
        }
    }

    private void file(HttpExchange x, String method, String name) throws IOException {
        byte[] data = files.get(name);
        if (data == null) {
            error(x, 404, "not found");
        } else if (!method.equals("GET")) {
            x.getResponseHeaders().set("Allow", "GET");
            error(x, 405, "GET only");
        } else {
            write(x, 200, TYPES.get(name.substring(name.lastIndexOf('.') + 1)), data, null);
        }
    }

    private void open(HttpExchange x, String method) throws IOException {
        if (!method.equals("POST")) {
            x.getResponseHeaders().set("Allow", "POST");
            error(x, 405, "POST only");
        } else if (!Door.same(control, x.getRequestHeaders().getFirst(CONTROL_HEADER))) {
            error(x, 403, "wrong key");
        } else {
            json(x, 200, Map.of("page", page()));
        }
    }

    private void api(HttpExchange x, String method, String path) throws IOException {
        if (!method.equals("GET") && !method.equals("POST")) {
            x.getResponseHeaders().set("Allow", "GET, POST");
            error(x, 405, "GET or POST");
            return;
        }
        boolean post = method.equals("POST");
        String type = x.getRequestHeaders().getFirst("Content-Type");
        boolean file = post && path.equals(Engine.BACKUP_UPLOAD);
        if (post && (type == null || !type.toLowerCase(Locale.ROOT).startsWith(file ? BYTES : "application/json"))) {
            error(x, 415, file ? "a file only" : "JSON only"); // a form of another site cannot send either
            return;
        }
        if (post && path.equals("/enter")) {
            enter(x);
            return;
        }
        // before the body is read into memory
        if (!door.admits(x.getRequestHeaders().getFirst("X-Tegami-Token"))) {
            error(x, 403, "this page is closed");
            return;
        }
        if (post && path.equals("/quit")) {
            json(x, 200, Map.of("ok", true));
            quit.run();
            return;
        }
        Object body = file ? x.getRequestBody() : post ? x.getRequestBody().readNBytes(MAX_BODY + 1) : null;
        Object[] r = engine.apply(new Object[] {method, path, x.getRequestURI().getRawQuery(), body, engineToken});
        if (r[2] instanceof Path made) {
            try (InputStream in = Files.newInputStream(made)) {
                head(x, (Integer) r[0], (String) r[1], Files.size(made), (String) r[3]);
                in.transferTo(x.getResponseBody());
            } finally {
                Files.deleteIfExists(made);
            }
        } else {
            write(x, (Integer) r[0], (String) r[1], (byte[]) r[2], (String) r[3]);
        }
    }

    private void enter(HttpExchange x) throws IOException {
        String token = null;
        byte[] body = x.getRequestBody().readNBytes(MAX_SMALL_BODY + 1);
        if (body.length <= MAX_SMALL_BODY) {
            try {
                token = Json.object(new String(body, StandardCharsets.UTF_8)).get("code") instanceof String code
                        ? door.enter(code) : null;
            } catch (Json.ParseException e) {
                // no token
            }
        }
        if (token == null) {
            error(x, 403, "this address has been used, or is too old");
        } else {
            json(x, 200, Map.of("token", token));
        }
    }

    private static void error(HttpExchange x, int status, String text) throws IOException {
        json(x, status, Map.of("error", text));
    }

    private static void json(HttpExchange x, int status, Map<String, Object> body) throws IOException {
        write(x, status, JSON, Json.write(body).getBytes(StandardCharsets.UTF_8), null);
    }

    private static void write(HttpExchange x, int status, String type, byte[] body, String filename)
            throws IOException {
        head(x, status, type, body.length, filename);
        if (body.length > 0) {
            try (OutputStream out = x.getResponseBody()) {
                out.write(body);
            }
        }
    }

    private static void head(HttpExchange x, int status, String type, long length, String filename) throws IOException {
        Headers h = x.getResponseHeaders();
        h.set("Content-Type", type);
        if (filename != null) {
            h.set("Content-Disposition", "attachment; filename=\"" + filename.replaceAll("[^A-Za-z0-9._-]", "_")
                    + "\"; filename*=UTF-8''"
                    + URLEncoder.encode(filename, StandardCharsets.UTF_8).replace("+", "%20"));
        }
        // 0 would mean a length not known
        x.sendResponseHeaders(status, length == 0 ? -1 : length);
    }

    @Override
    public void close() {
        server.stop(0);
        threads.shutdownNow();
    }
}
