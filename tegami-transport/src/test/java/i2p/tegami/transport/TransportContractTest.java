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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.XWing;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.comm.CommPacket;
import i2p.tegami.protocol.comm.CommPackets;
import i2p.tegami.protocol.comm.FindCloseNodes;
import i2p.tegami.protocol.comm.PeerListRequest;
import i2p.tegami.protocol.comm.Response;
import i2p.tegami.protocol.comm.RetrieveRequest;
import i2p.tegami.protocol.comm.Status;
import i2p.tegami.protocol.comm.StoreRequest;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.Fragment;
import i2p.tegami.protocol.data.PeerList;

/**
 * Behaviour every transport must show, run on the simulated network and on a
 * real I2P router (M2 completion criterion). Subclasses supply the network.
 */
abstract class TransportContractTest {
    static final ProtocolParams P = ProtocolParams.DEFAULT;
    static final SecureRandom RANDOM = new SecureRandom();

    /** Three nodes on one network, and a way to wait. */
    interface Harness extends AutoCloseable {
        Transport node(int i);

        Scheduler scheduler();

        /** Waits for {@code f}, letting (virtual or real) time pass; at most {@code maxMillis}. */
        <T> T await(CompletableFuture<T> f, long maxMillis) throws Exception;

        /** Lets {@code millis} pass. */
        void settle(long millis) throws Exception;

        @Override
        void close();
    }

    abstract Harness open() throws Exception;

    Harness h;

    @BeforeEach
    void setUp() throws Exception {
        h = open();
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    Messenger messenger(int node, RateLimits limits, Duration timeout) {
        return new Messenger(h.node(node), h.scheduler(), P, RANDOM, limits, timeout, 100);
    }

    Messenger messenger(int node) {
        return messenger(node, RateLimits.UNLIMITED, Messenger.DEFAULT_TIMEOUT);
    }

    static I2PDestination someDestination() {
        byte[] seed = new byte[32];
        RANDOM.nextBytes(seed);
        return I2PDestination.build(new Ed25519PrivateKeyParameters(seed).generatePublicKey().getEncoded(), 0,
                (byte) 7);
    }

    @Test
    void requestAndResponse() throws Exception {
        Messenger a = messenger(0);
        Messenger b = messenger(1);
        PeerList peers = new PeerList(List.of(new PeerList.Peer(someDestination(), 1)));
        AtomicReference<I2PDestination> seenFrom = new AtomicReference<>();
        b.setRequestHandler((from, req) -> {
            seenFrom.set(from);
            return req instanceof FindCloseNodes ? Reply.of(peers) : Reply.of(Status.GENERAL_ERROR);
        });
        Bytes32 key = Bytes32.random(RANDOM);
        AtomicReference<Bytes32> cid = new AtomicReference<>();
        Response r = h.await(a.request(b.localDestination(), c -> {
            cid.set(c);
            return new FindCloseNodes(c, key);
        }), 60_000);
        assertEquals(Status.SUCCESS, r.status());
        assertEquals(cid.get(), r.cid());
        assertArrayEquals(peers.encode(), r.dataPacket(P).encode());
        assertEquals(a.localDestination(), seenFrom.get(), "sender is authenticated by the transport");
        assertEquals(0, a.stats().pending());
    }

    /** An 8 KiB Email packet goes out in S and comes back in a response. */
    @Test
    void emailSizedPackets() throws Exception {
        Messenger a = messenger(0);
        Messenger b = messenger(1);
        XWing.KeyPair kem = XWing.generateKeyPair(RANDOM);
        Bytes32 m = Bytes32.random(RANDOM);
        EmailPacket e = EmailPacket.seal(new Fragment(m, Bytes32.random(RANDOM), 1, 2, null, 0, new byte[3000]),
                kem.publicKey(), P, RANDOM);
        List<DataPacket> stored = new ArrayList<>();
        b.setRequestHandler((from, req) -> {
            if (req instanceof StoreRequest s) {
                stored.add(s.data());
                return Reply.of(Status.SUCCESS);
            }
            if (req instanceof RetrieveRequest q && !stored.isEmpty()) {
                return Reply.of(stored.get(0));
            }
            return Reply.of(Status.NO_DATA);
        });
        assertEquals(Status.SUCCESS, h.await(a.request(b.localDestination(), c -> new StoreRequest(c, e)), 60_000)
                .status());
        Response r = h.await(a.request(b.localDestination(),
                c -> new RetrieveRequest(c, DataPacket.TYPE_EMAIL, e.key())), 60_000);
        EmailPacket back = (EmailPacket) r.dataPacket(P);
        back.verifyKey();
        assertArrayEquals(e.encode(), back.encode());
    }

    @Test
    void requestTimesOutWithoutAnswer() throws Exception {
        Messenger a = messenger(0, RateLimits.UNLIMITED, Duration.ofSeconds(5));
        messenger(1); // no handler: requests are ignored
        CompletableFuture<Response> f = a.request(h.node(1).localDestination(), PeerListRequest::new);
        ExecutionException ex = assertThrows(ExecutionException.class, () -> h.await(f, 60_000));
        assertInstanceOf(RequestTimeoutException.class, ex.getCause());
        assertEquals(1, a.stats().timeouts());
        assertEquals(0, a.stats().pending());
    }

    /** Spec 8.1: a response whose CID is not waiting, or comes from another node, is dropped. */
    @Test
    void responsesMustMatchCidAndSender() throws Exception {
        Messenger a = messenger(0);
        Transport rawB = h.node(1);
        Transport rawC = h.node(2);
        CompletableFuture<byte[]> atB = new CompletableFuture<>();
        rawB.setHandler((from, payload) -> atB.complete(payload));

        CompletableFuture<Response> f = a.request(rawB.localDestination(), PeerListRequest::new);
        CommPacket req = CommPackets.decode(h.await(atB, 60_000), P);

        // C knows the CID but is not the node asked: dropped.
        rawC.send(a.localDestination(), Response.of(req.cid(), Status.SUCCESS).encode());
        // B answers with a CID nobody is waiting for: dropped.
        rawB.send(a.localDestination(), Response.of(Bytes32.random(RANDOM), Status.SUCCESS).encode());
        h.settle(5_000);
        assertFalse(f.isDone());
        assertEquals(2, a.stats().unmatched());

        // The real answer is accepted.
        rawB.send(a.localDestination(), Response.of(req.cid(), Status.NO_DATA).encode());
        assertEquals(Status.NO_DATA, h.await(f, 60_000).status());
    }

    /** Spec 8.1: a request with an unknown VER is answered with status 8 and the same CID. */
    @Test
    void unknownVersionGetsStatus8() throws Exception {
        Messenger b = messenger(1);
        b.setRequestHandler((from, req) -> Reply.of(Status.SUCCESS));
        Transport raw = h.node(0);
        CompletableFuture<byte[]> answer = new CompletableFuture<>();
        raw.setHandler((from, payload) -> answer.complete(payload));
        Bytes32 cid = Bytes32.random(RANDOM);
        byte[] v2 = new ByteWriter().bytes(CommPacket.PREFIX).u8('A').u8(2).bytes32(cid).toByteArray();
        raw.send(b.localDestination(), v2);
        Response r = (Response) CommPackets.decode(h.await(answer, 60_000), P);
        assertEquals(Status.UNSUPPORTED_VERSION, r.status());
        assertEquals(cid, r.cid());
    }

    @Test
    void malformedDatagramsAreDropped() throws Exception {
        Messenger b = messenger(1);
        b.setRequestHandler((from, req) -> Reply.of(Status.SUCCESS));
        Transport raw = h.node(0);
        Bytes32 marker = Bytes32.random(RANDOM);
        List<byte[]> answers = java.util.Collections.synchronizedList(new ArrayList<>());
        CompletableFuture<Boolean> done = new CompletableFuture<>();
        raw.setHandler((from, payload) -> {
            answers.add(payload);
            if (java.util.Arrays.equals(java.util.Arrays.copyOfRange(payload, 6, 38), marker.bytes())) {
                done.complete(true);
            }
        });
        raw.send(b.localDestination(), new byte[] {1, 2, 3});
        raw.send(b.localDestination(), new ByteWriter().bytes(CommPacket.PREFIX).u8('?').u8(1)
                .bytes32(Bytes32.ZERO).toByteArray());
        h.settle(1_000);
        // a valid request, to know that the others have been processed
        raw.send(b.localDestination(), new PeerListRequest(marker).encode());
        h.await(done, 60_000);
        h.settle(2_000);
        assertEquals(2, b.stats().malformed());
        assertEquals(1, answers.size(), "only the valid request is answered");
    }

    /** Spec 6.5: over the per-sender limit, status 9 (once), then silence. */
    @Test
    void rateLimitPerSender() throws Exception {
        Messenger a = messenger(0, RateLimits.UNLIMITED, Duration.ofSeconds(10));
        Messenger b = messenger(1, new RateLimits(3, 0.001, 100), Messenger.DEFAULT_TIMEOUT);
        Messenger c = messenger(2);
        b.setRequestHandler((from, req) -> Reply.of(Status.SUCCESS));
        List<CompletableFuture<Response>> fs = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            fs.add(a.request(b.localDestination(), PeerListRequest::new));
        }
        int ok = 0;
        int limited = 0;
        int silent = 0;
        for (CompletableFuture<Response> f : fs) {
            try {
                Status s = h.await(f, 60_000).status();
                if (s == Status.SUCCESS) {
                    ok++;
                } else if (s == Status.RATE_LIMITED) {
                    limited++;
                }
            } catch (ExecutionException e) {
                assertInstanceOf(RequestTimeoutException.class, e.getCause());
                silent++;
            }
        }
        assertEquals(3, ok);
        // the fourth and fifth may arrive in either order and within one second: one 9, one silent drop
        assertEquals(1, limited);
        assertEquals(1, silent);
        // another sender is not affected
        assertEquals(Status.SUCCESS, h.await(c.request(b.localDestination(), PeerListRequest::new), 60_000).status());
    }

    @Test
    void oversizedDatagramIsRefused() {
        assertThrows(TransportException.class,
                () -> h.node(0).send(h.node(1).localDestination(), new byte[Protocol.MAX_DGRAM + 1]));
    }

    @Test
    void localDestinationIsEdDsa() {
        for (int i = 0; i < 3; i++) {
            byte[] enc = h.node(i).localDestination().encoded();
            assertEquals(I2PDestination.LENGTH, enc.length);
            assertEquals(7, enc[388]);
        }
        assertFalse(h.node(0).localDestination().equals(h.node(1).localDestination()));
    }
}
