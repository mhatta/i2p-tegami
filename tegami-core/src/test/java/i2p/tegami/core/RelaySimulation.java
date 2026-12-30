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

package i2p.tegami.core;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import i2p.tegami.dht.DhtConfig;
import i2p.tegami.dht.DhtNode;
import i2p.tegami.dht.MailNetwork;
import i2p.tegami.dht.MemoryPacketStore;
import i2p.tegami.dht.RelayKeys;
import i2p.tegami.dht.RelayedNetwork;
import i2p.tegami.dht.Relays;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.comm.StoreRequest;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.IndexCursor;
import i2p.tegami.protocol.relay.ReturnData;
import i2p.tegami.transport.DatagramHandler;
import i2p.tegami.transport.Messenger;
import i2p.tegami.transport.RateLimits;
import i2p.tegami.transport.Transport;
import i2p.tegami.transport.TransportException;
import i2p.tegami.transport.VirtualScheduler;
import i2p.tegami.transport.sim.NetworkConditions;
import i2p.tegami.transport.sim.SimNetwork;

/**
 * Measures work through relays on a simulated network, in virtual time; not a
 * test, but a program beside them. One run is one network with its own seed.
 *
 * <pre>
 * ops  SEED NODES MIN_MS MAX_MS LOSS RESEND ITEMS      single stores and fetches
 * mail SEED NODES MIN_MS MAX_MS LOSS RELAYED KBYTES    one mail to a private mailbox
 * </pre>
 *
 * <p>Prints CSV: {@code step,index,ms,ok}. The time to compute is not in it, nor are
 * limits of bandwidth: the simulated network has none.
 */
public final class RelaySimulation {
    private static final ProtocolParams P = ProtocolParams.DEFAULT;
    private static final long HOUR = 3_600_000L;

    private final VirtualScheduler scheduler = new VirtualScheduler(1_797_400_000_000L);
    private final SecureRandom random;
    private final List<DhtNode> nodes = new ArrayList<>();
    private final List<MemoryPacketStore> stores = new ArrayList<>();
    private final MailConfig config = MailConfig.DEFAULT.withPow(4, 0); // virtual time does not count work
    private final PrintStream out;

    /** Never sends the same bytes twice, as if relay packets were not sent again; requests all differ. */
    private static final class Once implements Transport {
        private final Transport to;
        private final Set<Integer> sent = new HashSet<>();

        Once(Transport to) {
            this.to = to;
        }

        @Override
        public void send(I2PDestination d, byte[] payload) throws TransportException {
            if (sent.add(31 * Arrays.hashCode(payload) + d.hashCode())) {
                to.send(d, payload);
            }
        }

        @Override
        public byte[] signingSeed() {
            return to.signingSeed();
        }

        @Override
        public I2PDestination localDestination() {
            return to.localDestination();
        }

        @Override
        public void setHandler(DatagramHandler h) {
            to.setHandler(h);
        }

        @Override
        public Connection connection() {
            return to.connection();
        }

        @Override
        public String connectionProblem() {
            return to.connectionProblem();
        }

        @Override
        public void onReconnect(Runnable task) {
            to.onReconnect(task);
        }

        @Override
        public void close() {
            to.close();
        }
    }

    private RelaySimulation(long seed, int size, NetworkConditions conditions, boolean resend, PrintStream out)
            throws Exception {
        this.out = out;
        random = SecureRandom.getInstance("SHA1PRNG");
        random.setSeed(seed); // before the first use: the sequence depends on the seed alone
        SimNetwork net = new SimNetwork(scheduler, conditions, seed);
        Random r = new Random(seed);
        List<I2PDestination> builtins = new ArrayList<>();
        List<Transport> transports = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            Transport t = net.addNode();
            t = resend ? t : new Once(t);
            transports.add(t);
            Messenger m = new Messenger(t, scheduler, P, random, RateLimits.DEFAULT, Messenger.DEFAULT_TIMEOUT,
                    Messenger.DEFAULT_MAX_PENDING);
            MemoryPacketStore s = new MemoryPacketStore();
            stores.add(s);
            nodes.add(new DhtNode(m, scheduler, s, DhtConfig.DEFAULT.withPowFloor(0), P, new Random(r.nextLong()),
                    () -> null));
            if (i < 3) {
                builtins.add(t.localDestination());
            }
        }
        for (int i = 0; i < size; i++) {
            await(nodes.get(i).bootstrap(builtins));
            nodes.get(i).start();
            nodes.get(i).enableRelaying(RelayKeys.load(null, nodes.get(i).localDestination(),
                    transports.get(i).signingSeed(), random));
        }
    }

    /** The result, or null if it failed. */
    private <T> T await(CompletableFuture<T> f) {
        if (!scheduler.runUntil(f::isDone, 24 * HOUR)) {
            throw new IllegalStateException("not done within a day of virtual time");
        }
        return f.handle((v, e) -> e == null ? v : null).join();
    }

    private Relays relays(int node) {
        Relays r = new Relays(nodes.get(node), Relays.Settings.DEFAULT, random);
        for (int i = 0; i < 30 && r.known() < nodes.size() - 1; i++) {
            await(r.refresh());
            scheduler.advance(120_000);
        }
        return r;
    }

    private void row(String step, int i, long start, boolean ok) {
        out.println(step + "," + i + "," + (scheduler.now() - start) + "," + (ok ? 1 : 0));
    }

    private boolean held(Bytes32 key) {
        return stores.stream().anyMatch(s -> s.emailMeta(key) != null);
    }

    private void ops(int items) throws Exception {
        Path dir = Files.createTempDirectory("relaysim");
        MailClient bob = client(dir.resolve("b"), nodes.get(2));
        Identity b = bob.createIdentity("Bob");
        byte[] kem = b.bundle(random).kemPublicKey();
        DhtNode me = nodes.get(0);
        Relays relays = relays(0);
        RelayedNetwork through = new RelayedNetwork(me, relays, () -> false);
        out.println("relays,0," + relays.known() + ",1");
        for (int i = 0; i < items; i++) {
            EmailPacket[] e = new EmailPacket[3];
            for (int j = 0; j < 3; j++) {
                e[j] = EmailPacket.seal(MessageCodec.encode(text("s", "body " + i), Bytes32.random(random), b.ah(), null,
                        null, null, 0, P, 16, random).get(0), kem, P, random).withWork(0);
            }
            // one path, once: does the packet get there?
            long t = scheduler.now();
            relays.send(new StoreRequest(Bytes32.random(random), e[0]));
            Bytes32 key = e[0].key();
            boolean there = scheduler.runUntil(() -> held(key), 120_000);
            row("store_path", i, t, there);
            // the whole operation: checked, and tried again
            t = scheduler.now();
            DhtNode.StoreResult s = await(through.store(e[1]));
            row("store_relayed", i, t, s != null && s.ok());
            t = scheduler.now();
            s = await(me.store(e[2]));
            row("store_direct", i, t, s != null && s.ok());
            scheduler.advance(60_000);
            Bytes32 k = e[2].key();
            if (!held(k)) {
                continue; // nothing to fetch
            }
            t = scheduler.now();
            Object[] r = await(relays.fetch(DataPacket.TYPE_EMAIL, k, 0, IndexCursor.START));
            row("fetch_path", i, t, r != null && (Integer) r[0] == ReturnData.FOUND);
            t = scheduler.now();
            DhtNode.Located<EmailPacket> l = await(through.retrieveEmailAt(k));
            row("fetch_relayed", i, t, l != null && l.value().isPresent());
            // by a node other than those above, without its own store
            stores.get(1).removeEmail(k);
            t = scheduler.now();
            l = await(nodes.get(1).retrieveEmailAt(k));
            row("fetch_direct", i, t, l != null && l.value().isPresent());
            scheduler.advance(60_000);
        }
    }

    private MailClient client(Path dir, MailNetwork network) throws Exception {
        return new MailClient(network, scheduler, LocalStore.create(dir, MailNet.PASSWORD, LocalStoreTest.cheap(),
                random), config, P, random);
    }

    private static byte[] text(String subject, String body) {
        return ("Subject: " + subject + "\r\n\r\n" + body).getBytes(StandardCharsets.UTF_8);
    }

    private byte[] attachment(int n) {
        byte[] b = new byte[n];
        random.nextBytes(b);
        return ("Subject: files\r\nMIME-Version: 1.0\r\nContent-Type: application/octet-stream\r\n"
                + "Content-Transfer-Encoding: base64\r\n\r\n" + Base64.getMimeEncoder().encodeToString(b) + "\r\n")
                .getBytes(StandardCharsets.US_ASCII);
    }

    private MailNetwork network(int node, boolean relayed) {
        return relayed ? new RelayedNetwork(nodes.get(node), relays(node), () -> false) : nodes.get(node);
    }

    private void mail(boolean relayed, int kbytes) throws Exception {
        Path dir = Files.createTempDirectory("relaysim");
        MailClient alice = client(dir.resolve("a"), network(0, relayed));
        MailClient bob = client(dir.resolve("b"), network(1, relayed));
        Identity a = alice.createIdentity("Alice");
        Identity b = bob.createIdentity("Bob");
        for (int i = 0; i < 5; i++) {
            await(alice.publishBundle(a));
            await(bob.publishBundle(b));
            scheduler.advance(60_000);
        }
        // Bob writes first, so that Alice knows his private mailbox
        for (int i = 0; i < 10 && alice.messages(a).isEmpty(); i++) {
            await(bob.send(b, a.address(), text("hello", "x"), true));
            await(alice.poll(a));
        }
        long t = scheduler.now();
        CompletableFuture<MailClient.SendResult> sent = alice.send(a, b.address(), attachment(kbytes * 1000), true);
        long[] done = {0};
        sent.whenComplete((v, e) -> done[0] = scheduler.now());
        // Bob looks a minute after the last look has ended, for up to six hours
        while (bob.messages(b).isEmpty() && scheduler.now() - t < 6 * HOUR) {
            CompletableFuture<?> poll = bob.poll(b, true);
            scheduler.runUntil(() -> arrived(bob, b) || poll.isDone(), HOUR);
            if (!arrived(bob, b)) {
                long next = scheduler.now() + 60_000;
                scheduler.runUntil(() -> arrived(bob, b) || scheduler.now() >= next, 60_000);
            }
        }
        row("arrived", 0, t, arrived(bob, b));
        MailClient.SendResult r = await(sent);
        out.println("sent,0," + (done[0] - t) + "," + (r != null ? 1 : 0));
        out.println("fragments,0," + (r == null ? 0 : r.fragments()) + "," + (r != null && r.privateMailbox() ? 1 : 0));
    }

    private static boolean arrived(MailClient c, Identity id) {
        try {
            return !c.messageIds(id).isEmpty();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 8) {
            System.err.println("usage: ops|mail SEED NODES MIN_MS MAX_MS LOSS RESEND|RELAYED ITEMS|KBYTES");
            System.exit(2);
        }
        NetworkConditions c = new NetworkConditions(Long.parseLong(args[3]), Long.parseLong(args[4]),
                Double.parseDouble(args[5]));
        boolean flag = Boolean.parseBoolean(args[6]);
        boolean ops = args[0].equals("ops");
        System.out.println("step,index,ms,ok");
        RelaySimulation s = new RelaySimulation(Long.parseLong(args[1]), Integer.parseInt(args[2]), c, !ops || flag,
                System.out);
        if (ops) {
            s.ops(Integer.parseInt(args[7]));
        } else {
            s.mail(flag, Integer.parseInt(args[7]));
        }
        System.exit(0);
    }
}
