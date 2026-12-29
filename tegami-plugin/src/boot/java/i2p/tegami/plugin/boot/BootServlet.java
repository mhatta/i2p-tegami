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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * Serves the web interface (static files in the webapp) and passes
 * {@code /api/*} to the engine. The pages run their own script only; every
 * response forbids framing by other sites and content sniffing.
 */
public final class BootServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    static final int MAX_BODY = 40 * 1024 * 1024;
    /** The one request whose body is a file of any length: Engine.BACKUP_UPLOAD, which this class cannot see. */
    static final String BACKUP_UPLOAD = "/restore/file";
    static final String CSP = "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data: blob:; media-src blob:;"
            + " connect-src 'self'; form-action 'none'; frame-ancestors 'self'; base-uri 'none'";
    private static final Map<String, String> FILES = Map.of(
            "/", "index.html",
            "/index.html", "index.html",
            "/app.js", "app.js",
            "/lang.js", "lang.js",
            "/style.css", "style.css",
            "/icon.svg", "icon.svg");
    /** The texts of the pages in one language, or the list of the languages. */
    private static final Pattern LANGUAGE = Pattern.compile("/(lang/[A-Za-z0-9-]{1,35}\\.json)");
    private static final Map<String, String> TYPES = Map.of(
            "html", "text/html; charset=UTF-8",
            "js", "text/javascript; charset=UTF-8",
            "json", "application/json; charset=UTF-8",
            "css", "text/css; charset=UTF-8",
            "svg", "image/svg+xml");

    @Override
    protected void service(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.setHeader("X-Frame-Options", "SAMEORIGIN");
        resp.setHeader("Referrer-Policy", "no-referrer");
        resp.setHeader("Content-Security-Policy", CSP);
        String path = req.getPathInfo() == null ? "/" : req.getPathInfo();
        String method = req.getMethod();
        if (path.startsWith("/api/")) {
            if (!method.equals("GET") && !method.equals("POST")) {
                resp.setHeader("Allow", "GET, POST");
                resp.sendError(405);
                return;
            }
            api(req, resp, method, path.substring(4));
            return;
        }
        if (!method.equals("GET") && !method.equals("HEAD")) {
            resp.setHeader("Allow", "GET, HEAD");
            resp.sendError(405);
            return;
        }
        Matcher language = LANGUAGE.matcher(path);
        String file = language.matches() ? language.group(1) : FILES.get(path);
        InputStream in = file == null ? null : getServletContext().getResourceAsStream("/" + file);
        if (in == null) {
            resp.sendError(404);
            return;
        }
        try (in) {
            resp.setContentType(TYPES.get(file.substring(file.lastIndexOf('.') + 1)));
            resp.setHeader("Cache-Control", "no-cache");
            if (method.equals("GET")) {
                in.transferTo(resp.getOutputStream());
            }
        }
    }

    private void api(HttpServletRequest req, HttpServletResponse resp, String method, String path)
            throws IOException {
        resp.setHeader("Cache-Control", "no-store");
        Object h = getServletContext().getAttribute(BootListener.ENGINE);
        if (!(h instanceof BootListener.Handle handle)) {
            Object err = getServletContext().getAttribute(BootListener.ENGINE + ".error");
            write(resp, 503, "application/json; charset=UTF-8", ("{\"error\":\"the engine is not running"
                    + (err == null ? "" : ": " + jsonEscape(err.toString())) + "\"}").getBytes(StandardCharsets.UTF_8),
                    null);
            return;
        }
        Object body = null;
        if (method.equals("POST")) {
            boolean file = path.equals(BACKUP_UPLOAD);
            if (!file && req.getContentLengthLong() > MAX_BODY) {
                write(resp, 413, "application/json; charset=UTF-8",
                        "{\"error\":\"request too large\"}".getBytes(StandardCharsets.UTF_8), null);
                return;
            }
            String ct = req.getContentType();
            if (ct == null || !ct.toLowerCase(java.util.Locale.ROOT).startsWith(file ? "application/octet-stream" : "application/json")) {
                write(resp, 415, "application/json; charset=UTF-8",
                        "{\"error\":\"JSON, or a file\"}".getBytes(StandardCharsets.UTF_8), null);
                return;
            }
            // the token first: whoever does not have it does not get a body read into the router's memory
            Object[] ok = handle.api.apply(new Object[] {"CHECK", path, null, null, req.getHeader("X-Tegami-Token")});
            if ((Integer) ok[0] != 200) {
                write(resp, (Integer) ok[0], (String) ok[1], (byte[]) ok[2], (String) ok[3]);
                return;
            }
            body = file ? req.getInputStream() : req.getInputStream().readNBytes(MAX_BODY + 1);
        }
        Object[] r = handle.api.apply(new Object[] {method, path, req.getQueryString(), body,
            req.getHeader("X-Tegami-Token")});
        if (r[2] instanceof Path made) {
            try (InputStream in = Files.newInputStream(made)) {
                head(resp, (Integer) r[0], (String) r[1], Files.size(made), (String) r[3]);
                in.transferTo(resp.getOutputStream());
            } finally {
                Files.deleteIfExists(made);
            }
        } else {
            write(resp, (Integer) r[0], (String) r[1], (byte[]) r[2], (String) r[3]);
        }
    }

    private static void write(HttpServletResponse resp, int status, String type, byte[] body, String filename)
            throws IOException {
        head(resp, status, type, body.length, filename);
        try (OutputStream out = resp.getOutputStream()) {
            out.write(body);
        }
    }

    private static void head(HttpServletResponse resp, int status, String type, long length, String filename) {
        resp.setStatus(status);
        resp.setContentType(type);
        if (filename != null) {
            String ascii = filename.replaceAll("[^A-Za-z0-9._-]", "_");
            resp.setHeader("Content-Disposition", "attachment; filename=\"" + ascii + "\"; filename*=UTF-8''"
                    + URLEncoder.encode(filename, StandardCharsets.UTF_8).replace("+", "%20"));
        }
        resp.setContentLengthLong(length);
    }

    private static String jsonEscape(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') {
                b.append('\\').append(c);
            } else if (c < 0x20 || c == '<' || c == '>') {
                b.append(String.format("\\u%04x", (int) c));
            } else {
                b.append(c);
            }
        }
        return b.toString();
    }
}
