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
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;

import i2p.tegami.core.Identity;
import i2p.tegami.core.LocalStore;
import i2p.tegami.core.MailClient;
import i2p.tegami.core.MailConfig;
import i2p.tegami.core.Sending;
import i2p.tegami.crypto.store.KdfParameters;
import i2p.tegami.dht.Node;
import i2p.tegami.dht.RelayedNetwork;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.transport.Scheduler;

/**
 * How long mail takes from one node to another on the network that is in use,
 * through relays, as with the mail programs: two identities are made for it.
 *
 * <pre>
 * bundle         until a new address can be written to; the variant is the size of the mail in KiB
 * mail-sent      until the sender knows that all of a mail is stored
 * mail-received  until the recipient has it, from the same start
 * </pre>
 */
final class MailMeasurement implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(MailMeasurement.class.getName());
    private static final long MINUTE = 60_000L;
    /** As often as the programs look when they are in use. */
    private static final Duration POLL = Duration.ofMinutes(1);

    private final Clock clock;
    private final Samples out;
    private final SecureRandom random = new SecureRandom();
    private final MailClient from;
    private final MailClient to;
    private final Identity alice;
    private final Identity bob;

    MailMeasurement(Node a, Node b, Path dir, Scheduler scheduler, Clock clock, Samples out) throws Exception {
        this.clock = clock;
        this.out = out;
        this.from = client(a, dir.resolve("mail-a"), scheduler);
        this.to = client(b, dir.resolve("mail-b"), scheduler);
        this.alice = from.createIdentity("a");
        this.bob = to.createIdentity("b");
    }

    private MailClient client(Node n, Path dir, Scheduler scheduler) throws Exception {
        byte[] password = Base64.getEncoder().encode(Sessions.random(random, 24)); // nobody needs it again
        LocalStore store = LocalStore.create(dir, password, new KdfParameters(8, 1, 1,
                Sessions.random(random, KdfParameters.SALT_SIZE)), random);
        return new MailClient(new RelayedNetwork(n.dht(), n.relays(), () -> false), scheduler, store, MailConfig.DEFAULT,
                ProtocolParams.DEFAULT, random);
    }

    private void took(String what, Object variant, boolean ok, long since) throws IOException {
        long ms = clock.now() - since;
        out.add(clock.now(), what, variant, ok, ms);
        LOG.log(Level.INFO, what + " " + variant + ": " + (ok ? Report.seconds(ms) : "failed after " + Report.seconds(ms)));
    }

    /** Publishes both addresses, and lets each get a private mailbox from the other, which long mail needs. */
    boolean prepare() throws Exception {
        for (MailClient m : List.of(from, to)) {
            long t = clock.now();
            CompletableFuture<Void> f = m.publishBundle(m == from ? alice : bob);
            boolean ok = clock.until(f::isDone, 60 * MINUTE) && !f.isCompletedExceptionally();
            took("bundle", "", ok, t);
            if (!ok) {
                return false;
            }
        }
        from.start(POLL);
        to.start(POLL);
        return mail(to, bob, from, alice, 0, "first");
    }

    /** A mail of {@code kib} KiB that cannot be compressed. */
    boolean mail(int kib) throws Exception {
        return mail(from, alice, to, bob, kib, String.valueOf(kib));
    }

    private boolean mail(MailClient a, Identity sender, MailClient b, Identity recipient, int kib, String variant)
            throws Exception {
        int before = b.messageIds(recipient).size();
        StringBuilder text = new StringBuilder("Subject: measurement\r\n\r\n");
        // Base64 of random bytes compresses back to about their size
        text.append(Base64.getMimeEncoder().encodeToString(Sessions.random(random, kib * 1024)));
        long t = clock.now();
        Sending progress = new Sending();
        CompletableFuture<MailClient.SendResult> f = a.send(sender, recipient.address(),
                text.toString().getBytes(StandardCharsets.US_ASCII), true, progress);
        long[] sent = {0};
        f.whenComplete((v, e) -> sent[0] = clock.now());
        long most = 30 * MINUTE + kib * 6_000L;
        boolean got = clock.until(() -> has(b, recipient, before + 1) || f.isCompletedExceptionally(), most);
        got = got && has(b, recipient, before + 1);
        took("mail-received", variant, got, t);
        clock.until(f::isDone, 30 * MINUTE);
        boolean ok = f.isDone() && !f.isCompletedExceptionally();
        out.add(clock.now(), "mail-sent", variant, ok, (sent[0] == 0 ? clock.now() : sent[0]) - t);
        out.add(clock.now(), "#fragments", variant, true, progress.total());
        LOG.log(Level.INFO, "mail-sent " + variant + ": " + (ok ? Report.seconds(sent[0] - t) : "failed") + ", "
                + progress.stored() + " of " + progress.total() + " fragments");
        return got;
    }

    private static boolean has(MailClient m, Identity id, int n) {
        try {
            return m.messageIds(id).size() >= n;
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @Override
    public void close() {
        from.close();
        to.close();
    }
}
