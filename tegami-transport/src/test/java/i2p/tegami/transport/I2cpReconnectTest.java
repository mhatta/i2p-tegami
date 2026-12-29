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

package i2p.tegami.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import net.i2p.data.Hash;
import net.i2p.data.Lease;
import net.i2p.data.TunnelId;
import net.i2p.data.i2cp.BandwidthLimitsMessage;
import net.i2p.data.i2cp.CreateLeaseSet2Message;
import net.i2p.data.i2cp.CreateSessionMessage;
import net.i2p.data.i2cp.DisconnectMessage;
import net.i2p.data.i2cp.GetBandwidthLimitsMessage;
import net.i2p.data.i2cp.GetDateMessage;
import net.i2p.data.i2cp.I2CPMessage;
import net.i2p.data.i2cp.I2CPMessageException;
import net.i2p.data.i2cp.I2CPMessageHandler;
import net.i2p.data.i2cp.RequestVariableLeaseSetMessage;
import net.i2p.data.i2cp.SessionId;
import net.i2p.data.i2cp.SessionStatusMessage;
import net.i2p.data.i2cp.SetDateMessage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.transport.Transport.Connection;
import i2p.tegami.transport.i2cp.I2cpConfig;
import i2p.tegami.transport.i2cp.I2cpTransport;

/** A session outlives its router: with a stand-in for a router, which knows as much I2CP as it takes to open one. */
class I2cpReconnectTest {
    @TempDir
    Path tmp;

    /** Accepts sessions, and can stop as a router that is shut down does, or as one that is killed. */
    private static final class Router implements AutoCloseable {
        private final ServerSocket server = new ServerSocket();
        private final Thread acceptor;
        private volatile Socket client;
        /** Counted when the last message of a client arrives, which has its session up by then: wait for it. */
        final AtomicInteger sessions = new AtomicInteger();
        /** How often it was asked for its limits. */
        final AtomicInteger asked = new AtomicInteger();
        /** Takes everything and answers nothing, as a process that was stopped. */
        volatile boolean frozen;
        /** Does not know the question for the limits. */
        volatile boolean old;

        Router(int port) throws IOException {
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port));
            acceptor = daemon(() -> {
                while (true) {
                    Socket s = server.accept();
                    if (server.isClosed()) {
                        s.close(); // it came while this was closing
                        return;
                    }
                    client = s;
                    daemon(() -> serve(s));
                }
            });
        }

        private interface Task {
            void run() throws Exception;
        }

        private static Thread daemon(Task task) {
            Thread t = new Thread(() -> {
                try {
                    task.run();
                } catch (Exception e) {
                    // the socket was closed
                }
            });
            t.setDaemon(true);
            t.start();
            return t;
        }

        int port() {
            return server.getLocalPort();
        }

        private void serve(Socket s) throws Exception {
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            in.read(); // the protocol byte
            while (true) {
                I2CPMessage m = I2CPMessageHandler.readMessage(in);
                if (frozen) {
                    continue;
                }
                synchronized (this) { // not in the middle of a goodbye
                    answer(m, out);
                    out.flush();
                }
            }
        }

        private void answer(I2CPMessage m, OutputStream out) throws Exception {
            if (m instanceof GetBandwidthLimitsMessage) {
                asked.incrementAndGet();
                if (!old) {
                    new BandwidthLimitsMessage(100, 100).writeMessage(out);
                }
            } else if (m instanceof GetDateMessage) {
                new SetDateMessage("0.9.70").writeMessage(out);
            } else if (m instanceof CreateSessionMessage) {
                SessionId id = new SessionId(7);
                SessionStatusMessage created = new SessionStatusMessage();
                created.setSessionId(id);
                created.setStatus(SessionStatusMessage.STATUS_CREATED);
                created.writeMessage(out);
                Lease l = new Lease();
                l.setGateway(new Hash(new byte[32]));
                l.setTunnelId(new TunnelId(5));
                l.setEndDate(System.currentTimeMillis() + 600_000);
                RequestVariableLeaseSetMessage r = new RequestVariableLeaseSetMessage();
                r.setSessionId(id);
                r.addEndpoint(l);
                r.writeMessage(out);
            } else if (m instanceof CreateLeaseSet2Message) {
                sessions.incrementAndGet();
            }
        }

        synchronized void sayGoodbye() throws IOException, I2CPMessageException {
            DisconnectMessage d = new DisconnectMessage();
            d.setReason("Router shutdown");
            d.writeMessage(client.getOutputStream());
            client.getOutputStream().flush();
        }

        @Override
        public void close() throws IOException {
            server.close();
            try {
                acceptor.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (client != null) {
                client.close();
            }
        }
    }

    private static void await(BooleanSupplier done) throws InterruptedException {
        for (int i = 0; !done.getAsBoolean(); i++) {
            assertTrue(i < 300, "within 30 seconds");
            Thread.sleep(100);
        }
    }

    @Test
    void afterARouterThatWasShutDown() throws Exception {
        comesBack(true);
    }

    @Test
    void afterARouterThatWasKilled() throws Exception {
        comesBack(false);
    }

    private void comesBack(boolean goodbye) throws Exception {
        Router router = new Router(0);
        int port = router.port();
        I2cpTransport t = I2cpTransport.open(new I2cpConfig("127.0.0.1", port, Map.of()), tmp.resolve("node.key"));
        try {
            AtomicInteger again = new AtomicInteger();
            t.onReconnect(again::incrementAndGet);
            assertEquals(Connection.UP, t.connection());
            if (goodbye) {
                router.sayGoodbye();
                await(() -> t.connection() != Connection.UP); // before the socket is closed
            }
            router.close();
            await(() -> t.connection() == Connection.DOWN);
            assertNotNull(t.connectionProblem());
            assertThrows(TransportException.class, () -> t.send(t.localDestination(), new byte[1]));

            t.reconnectNow(); // there is no router yet
            assertEquals(Connection.CONNECTING, t.connection());
            await(() -> t.connection() == Connection.DOWN);

            try (Router next = new Router(port)) {
                t.reconnectNow();
                await(() -> again.get() == 1);
                assertEquals(Connection.UP, t.connection());
                assertNull(t.connectionProblem());
                // the library would connect the old session again after 10 seconds
                Thread.sleep(11_000);
                assertEquals(1, next.sessions.get());
                assertEquals(Connection.UP, t.connection());
                t.send(t.localDestination(), new byte[1]);
            }
        } finally {
            router.close();
            t.close();
        }
    }

    @Test
    void closingEndsTheAttempts() throws Exception {
        Router router = new Router(0);
        int port = router.port();
        I2cpTransport t = I2cpTransport.open(new I2cpConfig("127.0.0.1", port, Map.of()), tmp.resolve("node.key"));
        router.close();
        await(() -> t.connection() == Connection.DOWN);
        t.close();
        try (Router next = new Router(port)) {
            t.reconnectNow();
            Thread.sleep(11_000);
            assertEquals(0, next.sessions.get());
        }
    }

    @Test
    void connectsAgainWithoutBeingAsked() throws Exception {
        Router router = new Router(0);
        int port = router.port();
        try (I2cpTransport t = I2cpTransport.open(new I2cpConfig("127.0.0.1", port, Map.of()), tmp.resolve("node.key"))) {
            router.sayGoodbye();
            await(() -> t.connection() == Connection.DOWN);
            router.close();
            try (Router next = new Router(port)) {
                await(() -> t.connection() == Connection.UP);
                await(() -> next.sessions.get() == 1);
            }
        }
    }

    /** The connection stays open, but nobody is there: Android had frozen the router, say. */
    @Test
    void afterARouterThatFroze() throws Exception {
        try (Router router = new Router(0);
                I2cpTransport t = I2cpTransport.open(new I2cpConfig("127.0.0.1", router.port(), Map.of()),
                        tmp.resolve("node.key"))) {
            await(() -> router.asked.get() == 1);
            t.setSilence(500);
            await(() -> router.asked.get() >= 5);
            assertEquals(Connection.UP, t.connection(), "nothing to do, but it answers");
            router.frozen = true;
            await(() -> t.connection() != Connection.UP);
            assertNotNull(t.connectionProblem());
            assertThrows(TransportException.class, () -> t.send(t.localDestination(), new byte[1]));
            router.frozen = false;
            await(() -> t.connection() == Connection.UP);
            await(() -> router.sessions.get() == 2);
            t.send(t.localDestination(), new byte[1]);
        }
    }

    @Test
    void aRouterThatDoesNotKnowTheQuestionIsNotGivenUp() throws Exception {
        try (Router router = new Router(0)) {
            router.old = true;
            try (I2cpTransport t = I2cpTransport.open(new I2cpConfig("127.0.0.1", router.port(), Map.of()),
                    tmp.resolve("node.key"))) {
                t.setSilence(100);
                await(() -> router.asked.get() == 1);
                Thread.sleep(8_000);
                assertEquals(1, router.asked.get());
                assertEquals(Connection.UP, t.connection());
            }
        }
    }
}
