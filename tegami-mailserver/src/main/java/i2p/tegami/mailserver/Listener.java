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

package i2p.tegami.mailserver;

import java.io.Closeable;
import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * Accepts connections on 127.0.0.1 only (spec 11) and serves each on its own
 * thread, up to {@link #MAX_CONNECTIONS} at a time.
 */
final class Listener implements Closeable {
    static final int MAX_CONNECTIONS = 32;

    interface Handler {
        void serve(Conn c) throws IOException;
    }

    private final String name;
    private final ServerSocket server;
    private final Handler handler;
    private final Semaphore slots = new Semaphore(MAX_CONNECTIONS);
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    Listener(String name, int port, Handler handler) throws IOException {
        this.name = name;
        this.handler = handler;
        ServerSocket s = new ServerSocket();
        try {
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
        } catch (BindException e) {
            s.close();
            throw new IOException(name + " port " + port + " on 127.0.0.1 is in use by another program", e);
        }
        this.server = s;
    }

    void start() {
        Thread t = new Thread(this::acceptLoop, "Tegami " + name);
        t.setDaemon(true);
        t.start();
    }

    int port() {
        return server.getLocalPort();
    }

    private void acceptLoop() {
        while (!closed) {
            Socket s;
            try {
                s = server.accept();
            } catch (IOException e) {
                if (closed) {
                    return;
                }
                continue;
            }
            if (!slots.tryAcquire()) {
                closeQuietly(s);
                continue;
            }
            open.add(s);
            Thread t = new Thread(() -> {
                try (Conn c = new Conn(s)) {
                    c.setTimeout(30 * 60_000);
                    handler.serve(c);
                } catch (IOException | RuntimeException e) {
                    // the client went away, or sent something unusable
                } finally {
                    open.remove(s);
                    closeQuietly(s);
                    slots.release();
                }
            }, "Tegami " + name + " connection");
            t.setDaemon(true);
            t.start();
        }
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException e) {
            // closing anyway
        }
    }

    @Override
    public void close() throws IOException {
        closed = true;
        server.close();
        for (Socket s : open) {
            closeQuietly(s);
        }
    }
}
