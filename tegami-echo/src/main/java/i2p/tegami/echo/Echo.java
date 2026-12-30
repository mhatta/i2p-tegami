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

package i2p.tegami.echo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import i2p.tegami.client.ClientException;
import i2p.tegami.client.ContactEntry;
import i2p.tegami.client.MessageSummary;
import i2p.tegami.client.Mime;
import i2p.tegami.client.Recipients;
import i2p.tegami.client.RelayMode;
import i2p.tegami.client.SentMail;
import i2p.tegami.client.TegamiClient;
import i2p.tegami.core.Identity;
import i2p.tegami.core.ReceivedMessage;
import i2p.tegami.crypto.PrivateFile;
import i2p.tegami.crypto.store.MasterKey;
import i2p.tegami.transport.Scheduler;

/**
 * Answers each signed mail once, to the address that signed it, and deletes
 * both then. Which mails are being answered is written down before an answer
 * goes out, so that a restart neither forgets one nor answers it again.
 */
public final class Echo implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(Echo.class.getName());
    private static final String JOBS = "echo";
    private static final long TICK_MS = 15_000;
    static final long RETRY_MS = 20 * 60_000L;
    private static final long DAY_MS = 86_400_000;
    static final int MAX_TRIES = 3;
    /** Answers on their way at the same time. */
    private static final int AT_ONCE = 4;

    private final EchoConfig config;
    private final TegamiClient client;
    private final Scheduler scheduler;
    private final Limits limits;
    private final LongSupplier free;
    /** By the ID of the mail that is answered. */
    private final Map<String, Job> jobs = new LinkedHashMap<>();
    private final Map<String, Integer> counts = new LinkedHashMap<>();
    private String address;
    private long nextCheck;
    private long nextSummary;
    private boolean full;
    private boolean closed;

    /** An answer to {@code to}; {@code sent} is the ID of the one on its way, if there is one. */
    private record Job(String to, String sent, int tries, long next) {
    }

    /** @param free the bytes that are free on the disk with the data */
    Echo(EchoConfig config, TegamiClient client, Scheduler scheduler, SecureRandom random, LongSupplier free) {
        this.config = config;
        this.client = client;
        this.scheduler = scheduler;
        this.free = free;
        this.limits = new Limits(config.perAddress(), config.perHour(), random);
        this.nextSummary = scheduler.now() + DAY_MS;
    }

    /** Opens the store, making it, its key and the address at the first start. */
    synchronized void open(SecureRandom random) throws IOException {
        openStore(client, config, random);
        client.setAutoLockMinutes(0);
        client.setRelays(RelayMode.ALWAYS);
        client.setConfirmDelivery(false);
        client.setOffersPrivateMailbox(false); // to be read for half a year, for everybody who ever tried
        Identity id = client.identities().isEmpty() ? client.createIdentity(config.name()) : client.identities().get(0);
        address = id.address().toString();
        if (!id.name().equals(config.name())) {
            client.renameIdentity(address, config.name());
        }
        client.setTakesAnonymous(address, false);
        readJobs();
        scheduler.schedule(TICK_MS, this::run);
    }

    static void openStore(TegamiClient client, EchoConfig config, SecureRandom random) throws IOException {
        Path file = config.keyFile();
        if (client.status().initialized()) {
            if (!client.unlockWithKey(() -> key(file))) {
                throw new IOException("the store does not open with " + file);
            }
            return;
        }
        byte[] key;
        if (Files.exists(file)) {
            key = key(file);
        } else {
            key = new byte[MasterKey.SIZE];
            random.nextBytes(key);
            Files.createDirectories(file.toAbsolutePath().getParent());
            PrivateFile.write(file, key); // first: a store without its key would be lost
        }
        try {
            client.setupWithKey(key);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    private static byte[] key(Path file) throws IOException {
        byte[] key = Files.readAllBytes(file);
        if (key.length != MasterKey.SIZE) {
            throw new IOException(file + " must hold " + MasterKey.SIZE + " bytes");
        }
        return key;
    }

    public synchronized String address() {
        return address;
    }

    private void run() {
        synchronized (this) {
            if (closed) {
                return;
            }
            try {
                step();
            } catch (IOException | RuntimeException | Error e) { // out of memory, say: nobody would start this again
                LOG.log(Level.WARNING, "an error; going on", e);
            }
            scheduler.schedule(TICK_MS, this::run);
        }
    }

    private void step() throws IOException {
        long now = scheduler.now();
        if (now >= nextSummary) {
            LOG.log(Level.INFO, "in the last 24 hours: {0}", counts.isEmpty() ? "nothing" : counts);
            counts.clear();
            nextSummary = now + DAY_MS;
        }
        settle(now);
        takeNew(now);
        answer(now);
        if (now >= nextCheck) {
            nextCheck = now + config.poll().toMillis();
            boolean was = full;
            full = free.getAsLong() < config.minFree();
            if (full != was) {
                LOG.log(Level.WARNING, full ? "too little free disk: fetching no mail" : "enough free disk again");
            }
            if (!full) {
                try {
                    client.check(true);
                } catch (ClientException e) {
                    if (e.reason() != ClientException.Reason.NOT_CONNECTED) { // the client says so itself, and tries again
                        throw e;
                    }
                }
            }
        }
    }

    /** What became of the answers on their way. */
    private void settle(long now) throws IOException {
        for (Map.Entry<String, Job> e : List.copyOf(jobs.entrySet())) {
            Job j = e.getValue();
            if (j.sent() == null) {
                continue;
            }
            SentMail.State state;
            try {
                state = client.sent(j.sent()).state();
            } catch (ClientException x) {
                state = SentMail.State.FAILED; // the record is gone
            }
            if (state == SentMail.State.SENT) {
                done(e.getKey(), j.to(), "answered");
            } else if (state == SentMail.State.FAILED) {
                deleteSent(j.sent());
                failed(e.getKey(), j, now);
            }
        }
    }

    private void failed(String id, Job j, long now) throws IOException {
        if (j.tries() >= MAX_TRIES) {
            done(id, j.to(), "not sent");
        } else {
            jobs.put(id, new Job(j.to(), null, j.tries(), now + RETRY_MS));
            writeJobs();
        }
    }

    /** Deletes a mail, the answer to it, and what the store keeps of {@code from}, who may be {@code null}. */
    private void done(String id, String from, String how) throws IOException {
        Job j = jobs.get(id);
        delete(id); // before the job is forgotten, or the mail would be answered again
        if (j != null) {
            if (j.sent() != null) {
                deleteSent(j.sent());
            }
            jobs.remove(id);
            writeJobs();
        }
        if (from != null && !ContactEntry.isOld(from) && jobs.values().stream().noneMatch(o -> o.to().equals(from))) {
            client.forget(address, from);
        }
        counts.merge(how, 1, Integer::sum);
    }

    private void delete(String id) throws IOException {
        try {
            client.deleteMessage(address, id);
        } catch (ClientException e) {
            if (e.reason() != ClientException.Reason.NO_SUCH_MESSAGE) {
                throw e;
            }
        }
    }

    private void deleteSent(String id) throws IOException {
        try {
            client.deleteSent(id);
        } catch (ClientException e) {
            LOG.log(Level.FINE, "already gone", e);
        }
    }

    private void takeNew(long now) throws IOException {
        List<MessageSummary> all = new ArrayList<>(client.allMessages(address));
        all.sort(Comparator.comparingLong(MessageSummary::received));
        boolean more = false;
        for (MessageSummary m : all) {
            if (jobs.containsKey(m.id())) {
                continue;
            }
            String why = notToAnswer(m);
            if (why != null) {
                done(m.id(), m.signer(), why);
            } else if (!limits.take(m.signer(), now)) {
                done(m.id(), m.signer(), "above the limit");
            } else {
                jobs.put(m.id(), new Job(m.signer(), null, 0, now));
                more = true;
            }
        }
        if (more) {
            writeJobs();
        }
    }

    /** Why a mail gets no answer, or {@code null}. */
    private String notToAnswer(MessageSummary m) {
        // whom it names is not enough: a mail without a proven sender gets no answer
        if (m.signer() == null || ContactEntry.isOld(m.signer()) || m.signer().equals(address)) {
            return "not signed";
        }
        try {
            return Reply.isOne(Mime.parse(client.message(address, m.id()).message())) ? "from an echo" : null;
        } catch (IOException | RuntimeException | OutOfMemoryError | StackOverflowError e) { // it must not hold up the others
            LOG.log(Level.WARNING, "a mail could not be read", e);
            return "not readable";
        }
    }

    private void answer(long now) throws IOException {
        long busy = jobs.values().stream().filter(j -> j.sent() != null).count();
        for (Map.Entry<String, Job> e : List.copyOf(jobs.entrySet())) {
            Job j = e.getValue();
            if (busy >= AT_ONCE) {
                return;
            }
            if (j.sent() != null || j.next() > now) {
                continue;
            }
            String id = e.getKey();
            Job tried = new Job(j.to(), null, j.tries() + 1, now + RETRY_MS);
            try {
                ReceivedMessage m = client.message(address, id);
                Mime.Parsed mail = Mime.parse(m.message());
                jobs.put(id, tried);
                writeJobs();
                String sent = client.send(address, Recipients.to(j.to()), Reply.subject(mail),
                        Reply.text(config, m, mail), List.of(), true, new TegamiClient.Answered(address, id));
                jobs.put(id, new Job(j.to(), sent, tried.tries(), 0));
                writeJobs();
                busy++;
            } catch (ClientException x) {
                switch (x.reason()) {
                    case NO_SUCH_MESSAGE -> done(id, j.to(), "gone");
                    case NOT_CONNECTED, BUSY -> jobs.put(id, new Job(j.to(), null, j.tries(), now + 60_000));
                    default -> failed(id, tried, now);
                }
            } catch (RuntimeException | OutOfMemoryError | StackOverflowError x) { // it must not hold up the others
                LOG.log(Level.WARNING, "an answer could not be made", x);
                failed(id, tried, now);
            }
        }
    }

    private void writeJobs() throws IOException {
        List<Object> out = new ArrayList<>();
        jobs.forEach((id, j) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("to", j.to());
            m.put("sent", j.sent());
            m.put("tries", j.tries());
            m.put("next", j.next());
            out.add(m);
        });
        client.setDocument(JOBS, out);
    }

    private void readJobs() throws IOException {
        if (client.document(JOBS) instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m && m.get("id") instanceof String id && m.get("to") instanceof String to
                        && m.get("tries") instanceof Number tries && m.get("next") instanceof Number next) {
                    jobs.put(id, new Job(to, m.get("sent") instanceof String s ? s : null, tries.intValue(), next.longValue()));
                }
            }
        }
        // answers that went out just before the program stopped, and were not written down yet
        for (SentMail s : client.sent()) {
            if (jobs.values().stream().anyMatch(j -> s.id().equals(j.sent()))) {
                continue;
            }
            Map.Entry<String, Job> its = jobs.entrySet().stream()
                    .filter(e -> e.getValue().sent() == null && e.getValue().tries() > 0 && e.getValue().to().equals(s.to()))
                    .findFirst().orElse(null);
            if (its == null) {
                deleteSent(s.id());
            } else {
                its.setValue(new Job(s.to(), s.id(), its.getValue().tries(), 0));
            }
        }
    }

    /** How many mails were dealt with since the last summary, by what became of them. */
    synchronized Map<String, Integer> counts() {
        return Map.copyOf(counts);
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
        }
        client.close();
    }
}
