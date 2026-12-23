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

import java.io.IOException;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * The node's admin interface: read-only JSON over HTTP, on 127.0.0.1 only
 * (implementation plan, section 3: the JDK's built-in HTTP server).
 *
 * <pre>
 * GET /status   node, routing table, storage and traffic counters
 * GET /peers    the peers in the routing table
 * </pre>
 */
final class AdminServer implements AutoCloseable {
    private final HttpServer server;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Tegami-admin");
        t.setDaemon(true);
        return t;
    });

    AdminServer(int port, Map<String, Supplier<String>> routes) throws IOException {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 8);
        } catch (BindException e) {
            throw inUse(port, e);
        }
        for (Map.Entry<String, Supplier<String>> e : routes.entrySet()) {
            server.createContext(e.getKey(), x -> answer(x, e.getKey(), e.getValue()));
        }
        server.setExecutor(executor);
        server.start();
    }

    /**
     * Fails if the port cannot be had on 127.0.0.1, so that a node does not
     * build its tunnels first and then stop.
     */
    static void checkFree(int port) throws IOException {
        // the platform's default SO_REUSEADDR, as for the server itself: on
        // Windows, setting it would let the bind succeed on a port in use
        try (ServerSocket s = new ServerSocket()) {
            s.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
        } catch (BindException e) {
            throw inUse(port, e);
        }
    }

    private static IOException inUse(int port, BindException e) {
        return new IOException("admin.port " + port + " on 127.0.0.1 is in use by another program; "
                + "set another admin.port in the configuration, or 0 to turn the admin interface off", e);
    }

    int port() {
        return server.getAddress().getPort();
    }

    /** Whether a Host header names this computer: 127.0.0.1, [::1] or localhost, with any port. */
    static boolean localHost(String host) {
        if (host == null) {
            return false;
        }
        String h = host.trim().toLowerCase(java.util.Locale.ROOT);
        if (h.startsWith("[")) {
            int end = h.indexOf(']');
            return end > 0 && h.substring(1, end).equals("::1") && (end + 1 == h.length() || h.charAt(end + 1) == ':');
        }
        int colon = h.indexOf(':');
        String name = colon < 0 ? h : h.substring(0, colon);
        return name.equals("127.0.0.1") || name.equals("localhost");
    }

    private static void answer(HttpExchange x, String path, Supplier<String> body) throws IOException {
        try (x) {
            int code;
            byte[] out;
            if (!localHost(x.getRequestHeaders().getFirst("Host"))) {
                // a web page whose name was pointed at 127.0.0.1 (DNS rebinding) sends its own name
                code = 421;
                out = "{\"error\":\"use 127.0.0.1 or localhost\"}".getBytes(StandardCharsets.UTF_8);
            } else if (!"GET".equals(x.getRequestMethod())) {
                code = 405;
                out = "{\"error\":\"GET only\"}".getBytes(StandardCharsets.UTF_8);
            } else if (!x.getRequestURI().getPath().equals(path)) {
                code = 404;
                out = "{\"error\":\"not found\"}".getBytes(StandardCharsets.UTF_8);
            } else {
                code = 200;
                out = body.get().getBytes(StandardCharsets.UTF_8);
            }
            x.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            x.getResponseHeaders().set("Cache-Control", "no-store");
            x.sendResponseHeaders(code, out.length);
            try (OutputStream os = x.getResponseBody()) {
                os.write(out);
            }
        }
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
