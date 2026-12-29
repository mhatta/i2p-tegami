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

package i2p.tegami.transport.i2cp;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Level;
import java.util.logging.Logger;

import net.i2p.I2PAppContext;
import net.i2p.I2PException;
import net.i2p.client.I2PClient;
import net.i2p.client.I2PClientFactory;
import net.i2p.client.I2PSession;
import net.i2p.client.I2PSessionException;
import net.i2p.client.I2PSessionMuxedListener;
import net.i2p.client.datagram.Datagram2;
import net.i2p.client.datagram.I2PInvalidDatagramException;
import net.i2p.crypto.SigType;
import net.i2p.data.DataFormatException;
import net.i2p.data.Destination;

import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.transport.DatagramHandler;
import i2p.tegami.transport.Transport;
import i2p.tegami.transport.TransportException;

/**
 * Transport over an I2P router through I2CP, with every packet in one
 * Datagram2 (I2CP protocol 19) on port 0 (spec 6.1).
 * <p>
 * Datagram2 carries the sender's destination and a signature that also covers
 * the recipient's hash, so the router-side replay protection applies and
 * {@code from} can be trusted. Datagrams from destinations that are not EdDSA
 * are dropped (spec 6.1, MUST).
 * <p>
 * The destination's private keys are kept in an I2P private key file, created
 * with an EdDSA signing key on first use and readable only by the owner.
 * <p>
 * When the router goes away, the session is replaced by a new one for the same
 * destination as soon as there is a router again. The I2P library does so only
 * if the connection breaks, with waits of up to 5 minutes, and never if the
 * router said goodbye, so it is kept from trying. A router that is silent for
 * a while is asked whether it is there, and counts as gone if it is not.
 */
public final class I2cpTransport implements Transport {
    private static final Logger LOG = Logger.getLogger(I2cpTransport.class.getName());
    private static final int PORT = 0;

    /**
     * How long {@link #close()} waits for the router to finish with the
     * session. The Java router lets go of a session a moment after the client
     * has closed it, and until then refuses the destination as a duplicate.
     * Worse, 50 ms after it has refused a session it removes whatever session
     * and tunnels the destination has by then, so one opened in between never
     * gets tunnels, and I2P waits 5 minutes for them.
     */
    private static final long CLOSE_WAIT_MS = 200;
    /** From losing the router to the first attempt to connect again: it may only be restarting. */
    private static final long FIRST_RETRY_MS = 10_000;
    /** Between the attempts after that. */
    private static final long RETRY_MS = 60_000;
    /**
     * How long the router may say nothing before it is asked whether it is
     * still there. One that hangs, or that Android has frozen, keeps the
     * connection open, and everything sent to it is lost without an error.
     */
    private static final long SILENCE_MS = 60_000;
    /** How often it is asked before it is given up. */
    private static final int ASK_TIMES = 3;
    /** At least this long from one question without an answer to the next; the library waits 5 seconds by itself. */
    private static final long NO_ANSWER_MS = 4_500;
    /** How long {@link #close()} waits for the thread that connects again. */
    private static final long JOIN_MS = 5_000;

    private final I2PAppContext context;
    private final I2PClient client;
    private final Path keyFile;
    private volatile I2PSession session;
    private final I2PDestination local;
    private final Map<I2PDestination, Destination> destCache =
            Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
                private static final long serialVersionUID = 1L;

                @Override
                protected boolean removeEldestEntry(Map.Entry<I2PDestination, Destination> e) {
                    return size() > 1000;
                }
            });
    private volatile DatagramHandler handler;
    private volatile boolean closing;
    /** Whether the router may know this session. */
    private volatile boolean attempted;

    private final I2cpConfig config;

    private final List<Runnable> reconnected = new CopyOnWriteArrayList<>();
    // under this object's lock
    private Connection connection = Connection.CONNECTING;
    private String problem;
    private boolean retryNow;
    private Thread reconnecter;
    private Thread watcher;
    private volatile long silence = SILENCE_MS;
    /** When something last came from the router, in the time of {@link System#nanoTime}, which stands still while a phone sleeps. */
    private volatile long heard;

    private I2cpTransport(I2PClient client, Path keyFile, I2cpConfig config) throws IOException, I2PSessionException {
        this.context = I2PAppContext.getGlobalContext();
        this.client = client;
        this.keyFile = keyFile;
        this.config = config;
        this.session = newSession();
        try {
            this.local = I2PDestination.parse(session.getMyDestination().toByteArray());
        } catch (MalformedPacketException e) {
            throw new TransportException("key file " + keyFile + " is not an EdDSA destination", e);
        }
    }

    private I2PSession newSession() throws IOException, I2PSessionException {
        I2PSession s;
        try (InputStream in = Files.newInputStream(keyFile)) {
            s = client.createSession(in, config.sessionProperties());
        }
        s.addMuxedSessionListener(new Listener(), I2PSession.PROTO_DATAGRAM2, I2PSession.PORT_ANY);
        return s;
    }

    /**
     * Connects to the router, creating the key file first if it does not exist.
     * Returns once the session is up; the router may still be building tunnels.
     */
    public static I2cpTransport open(I2cpConfig config, Path keyFile) throws TransportException {
        I2cpTransport t = create(config, keyFile);
        try {
            t.connect();
        } catch (TransportException | RuntimeException e) {
            t.close();
            throw e;
        }
        return t;
    }

    /**
     * Makes the session without connecting it, creating the key file first if
     * it does not exist. Then {@link #connect()}; {@link #close()} from another
     * thread while it connects ends the attempt, so that whoever started it
     * can stop it (a plugin being stopped while the router builds tunnels).
     */
    public static I2cpTransport create(I2cpConfig config, Path keyFile) throws TransportException {
        I2PClient client = I2PClientFactory.createClient();
        try {
            if (!Files.exists(keyFile)) {
                createKeyFile(client, keyFile);
            }
            return new I2cpTransport(client, keyFile, config);
        } catch (TransportException e) {
            throw e;
        } catch (I2PSessionException | IOException e) {
            throw new TransportException("cannot open I2CP session to " + config.host() + ":" + config.port(), e);
        }
    }

    /** The Ed25519 seed of the destination's signing key (I2P keeps EdDSA private keys as their seed). */
    @Override
    public byte[] signingSeed() {
        byte[] k = session.getPrivateKey().getData();
        return k.length == 32 ? k.clone() : null;
    }

    /** Connects the session made by {@link #create}; fails if it was closed. */
    public void connect() throws TransportException {
        if (closing) {
            throw new TransportException("I2CP session closed before it connected");
        }
        attempted = true;
        try {
            session.connect();
        } catch (I2PSessionException e) {
            throw new TransportException("cannot open I2CP session to " + config.host() + ":" + config.port(), e);
        }
        if (closing) {
            // closed while connecting, after the router accepted the session
            close();
            throw new TransportException("I2CP session closed while it connected");
        }
        synchronized (this) {
            connection = Connection.UP;
            if (session.isClosed()) {
                lost(session); // the listener was called before this
            } else {
                watch(session);
            }
        }
    }

    // ---- when the router goes away

    @Override
    public synchronized Connection connection() {
        return connection;
    }

    @Override
    public synchronized String connectionProblem() {
        return problem;
    }

    @Override
    public synchronized void reconnectNow() {
        if (connection == Connection.DOWN && !closing) {
            connection = Connection.CONNECTING;
            retryNow = true;
            notifyAll();
        }
    }

    @Override
    public void onReconnect(Runnable task) {
        reconnected.add(task);
    }

    /** The router ended the session, or is gone. */
    private synchronized void lost(I2PSession s) {
        if (closing || s != session || connection != Connection.UP) {
            return; // whoever connects sees it fail
        }
        LOG.log(Level.WARNING, "lost the I2P router; connecting again when it is back");
        connection = Connection.DOWN;
        problem = "lost the connection to the I2P router at " + config.host() + ":" + config.port();
        retryNow = false;
        reconnecter = new Thread(this::reconnect, "Tegami reconnect");
        reconnecter.setDaemon(true);
        reconnecter.start();
    }

    /** Sets how long the router may say nothing before it is asked whether it is there; for tests. */
    public synchronized void setSilence(long millis) {
        silence = millis;
        notifyAll();
    }

    /** Looks after a session that is up; called with this object's lock. */
    private void watch(I2PSession s) {
        heard = System.nanoTime();
        watcher = new Thread(() -> watchOver(s), "Tegami router watch");
        watcher.setDaemon(true);
        watcher.start();
    }

    private boolean watched(I2PSession s) {
        return !closing && s == session && connection == Connection.UP;
    }

    private void watchOver(I2PSession s) {
        int[] limits = ask(s, null);
        if (limits == null) {
            // a router that does not know the question cannot be judged by it
            LOG.log(Level.FINE, "the router did not say its limits; it is not watched");
            return;
        }
        int unanswered = 0;
        while (true) {
            synchronized (this) {
                try {
                    while (watched(s)) {
                        long left = silence - (System.nanoTime() - heard) / 1_000_000;
                        if (left <= 0) {
                            break;
                        }
                        unanswered = 0;
                        wait(left);
                    }
                } catch (InterruptedException e) {
                    return; // only close() would
                }
                if (!watched(s)) {
                    return;
                }
            }
            int[] answer = ask(s, limits);
            if (answer != null) {
                limits = answer;
                heard = System.nanoTime();
                continue;
            }
            if (Thread.currentThread().isInterrupted() || ++unanswered < ASK_TIMES) {
                continue;
            }
            LOG.log(Level.WARNING, "the I2P router does not answer any more");
            lost(s);
            destroy(s);
            return;
        }
    }

    /**
     * Asks the router its limits, which costs it nothing. The library waits 5
     * seconds for the answer, also if it came before the wait began, and does
     * not tell whether it did; but each answer is an array of its own.
     *
     * @param before what this returned last, or {@code null}
     * @return the answer, or {@code null} if there is none
     */
    static int[] ask(I2PSession s, int[] before) {
        long start = System.nanoTime();
        try {
            int[] limits = s.bandwidthLimits();
            if (limits != null && limits != before) {
                return limits;
            }
        } catch (I2PSessionException | RuntimeException e) {
            LOG.log(Level.FINE, "cannot ask the router", e);
        }
        // not at once again: what is wrong may pass
        try {
            Thread.sleep(Math.max(0, NO_ANSWER_MS - (System.nanoTime() - start) / 1_000_000));
        } catch (InterruptedException x) {
            Thread.currentThread().interrupt();
        }
        return null;
    }

    private void reconnect() {
        long wait = FIRST_RETRY_MS;
        while (true) {
            synchronized (this) {
                long until = System.nanoTime() + wait * 1_000_000;
                try {
                    for (long left = wait; !closing && !retryNow && left > 0;
                            left = (until - System.nanoTime()) / 1_000_000) {
                        wait(left);
                    }
                } catch (InterruptedException e) {
                    return; // only close() would
                }
                if (closing) {
                    return;
                }
                retryNow = false;
                connection = Connection.CONNECTING;
            }
            if (connectAgain()) {
                LOG.log(Level.INFO, "connected to the I2P router again");
                for (Runnable r : reconnected) {
                    try {
                        r.run();
                    } catch (RuntimeException e) {
                        LOG.log(Level.WARNING, "after connecting again", e);
                    }
                }
                return;
            }
            wait = RETRY_MS;
        }
    }

    private boolean connectAgain() {
        I2PSession s = null;
        String why;
        try {
            s = newSession();
            synchronized (this) {
                if (closing) {
                    return false;
                }
                session = s; // close() ends the attempt
            }
            s.connect();
            synchronized (this) {
                if (!closing && !s.isClosed()) {
                    connection = Connection.UP;
                    problem = null;
                    watch(s);
                    return true;
                }
            }
            why = "the session was closed at once";
        } catch (I2PSessionException | IOException | RuntimeException e) {
            LOG.log(Level.FINE, "no I2P router yet", e);
            why = String.valueOf(e.getMessage());
        }
        if (s != null) {
            destroy(s);
            pause();
        }
        synchronized (this) {
            connection = Connection.DOWN;
            problem = why;
        }
        return false;
    }

    /** Threads of ours on which the library calls the listener because they end a session. */
    private static final Set<Thread> DESTROYING = ConcurrentHashMap.newKeySet();

    private static void destroy(I2PSession s) {
        DESTROYING.add(Thread.currentThread());
        try {
            s.destroySession();
        } catch (I2PSessionException e) {
            LOG.log(Level.FINE, "closing I2CP session", e);
        } finally {
            DESTROYING.remove(Thread.currentThread());
        }
    }

    /**
     * Keeps the library from connecting a lost session again, for ever and
     * even after it was destroyed, which would make two sessions for one
     * destination. It does so on the thread that called the listener, after
     * waiting for 10 seconds; interrupted in that wait it gives up. An
     * interrupt before the wait is lost while the library closes the socket.
     */
    private static void giveUp(Thread library) {
        Thread t = new Thread(() -> {
            try {
                for (int i = 0; i < 40 && library.isAlive(); i++) {
                    library.interrupt();
                    library.join(200);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "Tegami session end");
        t.setDaemon(true);
        t.start();
    }

    /** See {@link #CLOSE_WAIT_MS}. */
    private static void pause() {
        try {
            Thread.sleep(CLOSE_WAIT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void createKeyFile(I2PClient client, Path keyFile) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            client.createDestination(out, SigType.EdDSA_SHA512_Ed25519);
        } catch (I2PException e) {
            throw new IOException("cannot create destination", e);
        }
        Path dir = keyFile.toAbsolutePath().getParent();
        if (dir != null) {
            Files.createDirectories(dir);
        }
        i2p.tegami.crypto.PrivateFile.write(keyFile, out.toByteArray());
    }

    @Override
    public I2PDestination localDestination() {
        return local;
    }

    @Override
    public void send(I2PDestination to, byte[] payload) throws TransportException {
        if (payload.length > Protocol.MAX_DGRAM) {
            throw new TransportException("datagram of " + payload.length + " bytes exceeds MAX_DGRAM");
        }
        I2PSession session = this.session;
        if (session.isClosed()) {
            throw new TransportException("I2CP session closed");
        }
        try {
            Destination d = toI2P(to);
            byte[] dgram = Datagram2.make(context, session, payload, d.calculateHash());
            if (!session.sendMessage(d, dgram, I2PSession.PROTO_DATAGRAM2, PORT, PORT)) {
                throw new TransportException("router refused the datagram");
            }
        } catch (DataFormatException | I2PSessionException | IOException e) {
            throw new TransportException("cannot send to " + to, e);
        }
    }

    private Destination toI2P(I2PDestination d) throws DataFormatException, IOException {
        Destination cached = destCache.get(d);
        if (cached == null) {
            cached = Destination.create(new ByteArrayInputStream(d.encoded()));
            destCache.put(d, cached);
        }
        return cached;
    }

    @Override
    public void setHandler(DatagramHandler handler) {
        this.handler = handler;
    }

    /** Closes the session; when this returns, the same destination can be opened again. */
    @Override
    public void close() {
        I2PSession s;
        Thread r;
        Thread w;
        synchronized (this) {
            closing = true;
            connection = Connection.DOWN;
            s = session;
            r = reconnecter;
            w = watcher;
            notifyAll();
        }
        if (w != null) {
            w.interrupt();
        }
        destroy(s);
        for (Thread t : new Thread[] {r, w}) {
            if (t != null && t != Thread.currentThread()) {
                try {
                    t.join(JOIN_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        if (attempted) {
            pause();
        }
    }

    private final class Listener implements I2PSessionMuxedListener {
        @Override
        public void messageAvailable(I2PSession s, int msgId, long size, int proto, int fromPort, int toPort) {
            heard = System.nanoTime();
            if (proto != I2PSession.PROTO_DATAGRAM2) {
                return;
            }
            try {
                byte[] msg = s.receiveMessage(msgId);
                if (msg == null) {
                    return;
                }
                Datagram2 dg = Datagram2.load(context, s, msg);
                I2PDestination from = I2PDestination.parse(dg.getSender().toByteArray());
                DatagramHandler h = handler;
                if (h != null) {
                    h.onDatagram(from, dg.getPayload());
                }
            } catch (I2PSessionException | DataFormatException | I2PInvalidDatagramException
                    | MalformedPacketException e) {
                LOG.log(Level.FINE, "dropping datagram", e);
            }
        }

        @Override
        public void messageAvailable(I2PSession s, int msgId, long size) {
            // only the muxed variant is used
        }

        @Override
        public void reportAbuse(I2PSession s, int severity) {
        }

        @Override
        public void disconnected(I2PSession s) {
            lost(s);
            if (!DESTROYING.contains(Thread.currentThread())) {
                giveUp(Thread.currentThread());
            }
        }

        @Override
        public void errorOccurred(I2PSession s, String message, Throwable error) {
            if (!closing) {
                LOG.log(Level.WARNING, "I2CP error: " + message, error);
            }
        }
    }
}
