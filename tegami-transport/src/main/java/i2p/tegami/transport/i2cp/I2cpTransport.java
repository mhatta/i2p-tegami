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
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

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
 */
public final class I2cpTransport implements Transport {
    private static final System.Logger LOG = System.getLogger(I2cpTransport.class.getName());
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

    private final I2PAppContext context;
    private final I2PSession session;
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

    private I2cpTransport(I2PAppContext context, I2PSession session, I2PDestination local, I2cpConfig config) {
        this.context = context;
        this.session = session;
        this.local = local;
        this.config = config;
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
            I2PSession session;
            try (InputStream in = Files.newInputStream(keyFile)) {
                session = client.createSession(in, config.sessionProperties());
            }
            I2PDestination local;
            try {
                local = I2PDestination.parse(session.getMyDestination().toByteArray());
            } catch (MalformedPacketException e) {
                throw new TransportException("key file " + keyFile + " is not an EdDSA destination", e);
            }
            I2cpTransport t = new I2cpTransport(I2PAppContext.getGlobalContext(), session, local, config);
            session.addMuxedSessionListener(t.new Listener(), I2PSession.PROTO_DATAGRAM2, I2PSession.PORT_ANY);
            return t;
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
        Path tmp = keyFile.resolveSibling(keyFile.getFileName() + ".tmp");
        Files.write(tmp, out.toByteArray());
        try {
            Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException e) {
            // not POSIX
        }
        Files.move(tmp, keyFile, StandardCopyOption.ATOMIC_MOVE);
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
        closing = true;
        try {
            session.destroySession();
        } catch (I2PSessionException e) {
            LOG.log(System.Logger.Level.DEBUG, "closing I2CP session", e);
        }
        if (attempted) {
            try {
                Thread.sleep(CLOSE_WAIT_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private final class Listener implements I2PSessionMuxedListener {
        @Override
        public void messageAvailable(I2PSession s, int msgId, long size, int proto, int fromPort, int toPort) {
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
                LOG.log(System.Logger.Level.DEBUG, "dropping datagram", e);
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
            if (!closing) {
                LOG.log(System.Logger.Level.WARNING, "I2CP session disconnected");
            }
        }

        @Override
        public void errorOccurred(I2PSession s, String message, Throwable error) {
            if (!closing) {
                LOG.log(System.Logger.Level.WARNING, "I2CP error: " + message, error);
            }
        }
    }
}
