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

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.comm.CommPacket;
import i2p.tegami.protocol.comm.CommPackets;
import i2p.tegami.protocol.comm.Response;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.protocol.comm.UnsupportedVersionException;

/**
 * Requests and responses over a {@link Transport} (spec 8.1, 6.5).
 * <ul>
 * <li>Every request gets a fresh random {@code CID}. A response is accepted only
 *     if its {@code CID} belongs to a request still waiting and it comes from
 *     the node the request went to; anything else is dropped (MUST).</li>
 * <li>A request with no response within the timeout (30 s by default) fails
 *     with {@link RequestTimeoutException}.</li>
 * <li>Outgoing datagrams, requests and responses alike, can be kept under a
 *     byte rate ({@link #setSendRate}). Requests to each peer are kept within
 *     the peer's rate limit, assumed to be this node's own
 *     ({@link PeerPacer}). A request's timeout starts when it is actually
 *     sent.</li>
 * <li>Incoming requests pass a per-sender {@link RateLimiter}; refused ones are
 *     answered with status 9. Requests with an unknown {@code VER} are answered
 *     with status 8 (SHOULD). Malformed datagrams are dropped.</li>
 * </ul>
 * Incoming datagrams are handled on the {@link Scheduler}, never on the
 * transport's own thread.
 */
public final class Messenger implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(Messenger.class.getName());

    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);
    public static final int DEFAULT_MAX_PENDING = 10_000;

    private final Transport transport;
    private final Scheduler scheduler;
    private final ProtocolParams params;
    private final SecureRandom random;
    private final RateLimiter limiter;
    private final Duration timeout;
    private final int maxPending;
    private final Map<Bytes32, Pending> pending = new ConcurrentHashMap<>();
    private volatile RequestHandler handler;
    private volatile boolean closed;
    private volatile SendPacer pacer = SendPacer.unlimited();
    private final PeerPacer peers;

    private final AtomicLong sent = new AtomicLong();
    private final AtomicLong received = new AtomicLong();
    private final AtomicLong malformed = new AtomicLong();
    private final AtomicLong unmatched = new AtomicLong();
    private final AtomicLong timeouts = new AtomicLong();
    private final AtomicLong rateLimited = new AtomicLong();

    private static final class Pending {
        final I2PDestination peer;
        final byte type;
        final CompletableFuture<Response> future;
        volatile Scheduler.Cancellable timer;

        Pending(I2PDestination peer, byte type, CompletableFuture<Response> future) {
            this.peer = peer;
            this.type = type;
            this.future = future;
        }

        void cancelTimer() {
            Scheduler.Cancellable t = timer;
            if (t != null) {
                t.cancel();
            }
        }
    }

    /** Counters, for monitoring and tests. */
    public record Stats(long sent, long received, long malformed, long unmatched, long timeouts, long rateLimited,
            int pending) {
    }

    public Messenger(Transport transport, Scheduler scheduler, ProtocolParams params, SecureRandom random,
            RateLimits limits) {
        this(transport, scheduler, params, random, limits, DEFAULT_TIMEOUT, DEFAULT_MAX_PENDING);
    }

    public Messenger(Transport transport, Scheduler scheduler, ProtocolParams params, SecureRandom random,
            RateLimits limits, Duration timeout, int maxPending) {
        this.transport = transport;
        this.scheduler = scheduler;
        this.params = params;
        this.random = random;
        this.limiter = new RateLimiter(limits);
        this.peers = new PeerPacer(limits);
        this.timeout = timeout;
        this.maxPending = maxPending;
        transport.setHandler((from, payload) -> scheduler.execute(() -> onDatagram(from, payload)));
    }

    public I2PDestination localDestination() {
        return transport.localDestination();
    }

    /**
     * Keeps outgoing datagrams under {@code bytesPerSecond} (payload bytes;
     * the router adds its own overhead). 0, the default, means no limit.
     */
    public void setSendRate(long bytesPerSecond) {
        this.pacer = new SendPacer(bytesPerSecond);
    }

    public long sendRate() {
        return pacer.bytesPerSecond();
    }

    /** Sets the handler for incoming requests. Without one, requests are ignored. */
    public void setRequestHandler(RequestHandler handler) {
        this.handler = handler;
    }

    /**
     * Sends a request and waits for its response.
     *
     * @param build makes the request from a fresh correlation ID
     * @return completes with the response, or exceptionally with
     *         {@link RequestTimeoutException} or {@link TransportException}
     */
    public CompletableFuture<Response> request(I2PDestination to, Function<Bytes32, ? extends CommPacket> build) {
        return request(to, build, 0);
    }

    /**
     * As {@link #request(I2PDestination, Function)}, and sends the same
     * datagram once more if there is no answer {@code resendMillis} after the
     * first; 0 for never. An answer to either counts, and the time to wait is
     * not longer. Only for requests that may be handled twice.
     */
    public CompletableFuture<Response> request(I2PDestination to, Function<Bytes32, ? extends CommPacket> build,
            long resendMillis) {
        CompletableFuture<Response> f = new CompletableFuture<>();
        if (closed) {
            f.completeExceptionally(new TransportException("messenger closed"));
            return f;
        }
        if (pending.size() >= maxPending) {
            f.completeExceptionally(new TransportException("too many requests waiting"));
            return f;
        }
        Bytes32 cid = newCid();
        CommPacket p = build.apply(cid);
        if (!p.cid().equals(cid)) {
            throw new IllegalArgumentException("request must use the CID it was given");
        }
        if (p instanceof Response) {
            throw new IllegalArgumentException("a response is not a request");
        }
        Pending w = new Pending(to, p.type(), f);
        pending.put(cid, w);
        byte[] bytes = p.encode();
        afterTurn(to, () -> paced(bytes.length, () -> {
            sendRequest(cid, w, bytes);
            if (resendMillis > 0 && pending.get(cid) == w) {
                scheduleResend(cid, w, bytes, resendMillis);
            }
        }));
        return f;
    }

    /** Runs {@code r} when a request to {@code to} is within the peer's rate limit. */
    private void afterTurn(I2PDestination to, Runnable r) {
        long wait = peers.reserve(to, scheduler.now());
        if (wait == 0) {
            r.run();
        } else {
            scheduler.schedule(wait, r);
        }
    }

    private void sendRequest(Bytes32 cid, Pending w, byte[] bytes) {
        if (pending.get(cid) != w) {
            return; // closed while waiting for its turn
        }
        w.timer = scheduler.schedule(timeout.toMillis(), () -> expire(cid));
        try {
            transport.send(w.peer, bytes);
            sent.incrementAndGet();
        } catch (TransportException e) {
            pending.remove(cid);
            w.cancelTimer();
            w.future.completeExceptionally(e);
        }
    }

    private void scheduleResend(Bytes32 cid, Pending w, byte[] bytes, long after) {
        Scheduler.Cancellable t = scheduler.schedule(after, () -> {
            if (pending.get(cid) != w) {
                return;
            }
            afterTurn(w.peer, () -> paced(bytes.length, () -> {
                if (pending.get(cid) != w) {
                    return; // answered while this waited for its turn
                }
                try {
                    transport.send(w.peer, bytes);
                    sent.incrementAndGet();
                } catch (TransportException e) {
                    LOG.log(Level.FINE, "could not send a request again", e);
                }
            }));
        });
        w.future.whenComplete((r, e) -> t.cancel());
    }

    /** Runs {@code send} now if the send rate allows, otherwise when it does. */
    private void paced(int bytes, Runnable send) {
        long wait = pacer.reserve(bytes, scheduler.now());
        if (wait == 0) {
            send.run();
        } else {
            scheduler.schedule(wait, send);
        }
    }

    /**
     * Sends a packet that expects no response ({@code D}, {@code X}, {@code R}, {@code K}).
     * If a rate makes it wait, a later send error is only logged.
     */
    public void send(I2PDestination to, CommPacket packet) throws TransportException {
        if (closed) {
            throw new TransportException("messenger closed");
        }
        byte[] bytes = packet.encode();
        Runnable task = () -> {
            if (closed) {
                return;
            }
            try {
                transport.send(to, bytes);
                sent.incrementAndGet();
            } catch (TransportException e) {
                LOG.log(Level.FINE, "could not send packet", e);
            }
        };
        long now = scheduler.now();
        long peerWait = peers.reserve(to, now);
        if (peerWait > 0) {
            scheduler.schedule(peerWait, () -> paced(bytes.length, task));
            return;
        }
        long byteWait = pacer.reserve(bytes.length, now);
        if (byteWait > 0) {
            scheduler.schedule(byteWait, task);
            return;
        }
        transport.send(to, bytes);
        sent.incrementAndGet();
    }

    /** A fresh correlation ID from the cryptographic random source (spec 5.7). */
    public Bytes32 newCid() {
        Bytes32 cid;
        do {
            cid = Bytes32.random(random);
        } while (pending.containsKey(cid));
        return cid;
    }

    private void expire(Bytes32 cid) {
        Pending p = pending.remove(cid);
        if (p != null) {
            timeouts.incrementAndGet();
            p.future.completeExceptionally(new RequestTimeoutException(p.peer, p.type));
        }
    }

    private void onDatagram(I2PDestination from, byte[] payload) {
        if (closed) {
            return;
        }
        received.incrementAndGet();
        CommPacket p;
        try {
            p = CommPackets.decode(payload, params);
        } catch (UnsupportedVersionException e) {
            malformed.incrementAndGet();
            if (e.type() != CommPacket.TYPE_RESPONSE && admit(from)) {
                reply(from, Response.of(e.cid(), Status.UNSUPPORTED_VERSION));
            }
            return;
        } catch (MalformedPacketException e) {
            malformed.incrementAndGet();
            // Spec 8.2: a request whose header can be read but whose body is
            // invalid (for example S with DATA that is not E, I or B) gets
            // status 3. Datagrams without a readable header stay unanswered.
            Bytes32 cid = requestCid(payload);
            if (cid != null && handler != null && admit(from, cid)) {
                reply(from, Response.of(cid, Status.INVALID_PACKET));
            }
            return;
        }

        if (p instanceof Response r) {
            Pending w = pending.get(r.cid());
            if (w == null || !w.peer.equals(from) || !pending.remove(r.cid(), w)) {
                unmatched.incrementAndGet();
                return;
            }
            w.cancelTimer();
            w.future.complete(r);
            return;
        }

        if (!admit(from, p.cid())) {
            return;
        }
        RequestHandler h = handler;
        if (h == null) {
            return;
        }
        Reply rep;
        try {
            rep = h.handle(from, p);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "request handler failed", e);
            rep = Reply.of(Status.GENERAL_ERROR);
        }
        if (rep != null) {
            reply(from, new Response(p.cid(), rep.status(), rep.data()));
        }
    }

    /** Rate limit for a request; answers status 9 when refusing (at most once a second). */
    private boolean admit(I2PDestination from, Bytes32 cid) {
        switch (limiter.check(from, scheduler.now())) {
            case ALLOW:
                return true;
            case REFUSE_AND_NOTIFY:
                rateLimited.incrementAndGet();
                reply(from, Response.of(cid, Status.RATE_LIMITED));
                return false;
            default:
                rateLimited.incrementAndGet();
                return false;
        }
    }

    /** Rate limit for packets that are answered without a handler (status 8). */
    /**
     * The CID of a v1 request with a valid prefix and a known request type, or
     * {@code null} if the datagram is not recognisably a request.
     */
    private static Bytes32 requestCid(byte[] payload) {
        if (payload.length < CommPacket.HEADER_SIZE) {
            return null;
        }
        for (int i = 0; i < CommPacket.PREFIX.length; i++) {
            if (payload[i] != CommPacket.PREFIX[i]) {
                return null;
            }
        }
        byte type = payload[CommPacket.PREFIX.length];
        int ver = payload[CommPacket.PREFIX.length + 1] & 0xFF;
        if (!CommPackets.isKnownType(type) || type == CommPacket.TYPE_RESPONSE || ver != Protocol.VERSION) {
            return null;
        }
        int off = CommPacket.PREFIX.length + 2;
        return Bytes32.of(Arrays.copyOfRange(payload, off, off + Bytes32.SIZE));
    }

    private boolean admit(I2PDestination from) {
        return limiter.check(from, scheduler.now()) == RateLimiter.Decision.ALLOW;
    }

    private void reply(I2PDestination to, Response r) {
        byte[] bytes = r.encode();
        paced(bytes.length, () -> {
            if (closed) {
                return;
            }
            try {
                transport.send(to, bytes);
                sent.incrementAndGet();
            } catch (TransportException e) {
                LOG.log(Level.FINE, "could not send response", e);
            }
        });
    }

    public Stats stats() {
        return new Stats(sent.get(), received.get(), malformed.get(), unmatched.get(), timeouts.get(),
                rateLimited.get(), pending.size());
    }

    /** Fails every waiting request and stops handling datagrams. Does not close the transport. */
    @Override
    public void close() {
        closed = true;
        for (Bytes32 cid : pending.keySet()) {
            Pending p = pending.remove(cid);
            if (p != null) {
                p.cancelTimer();
                p.future.completeExceptionally(new TransportException("messenger closed"));
            }
        }
    }
}
