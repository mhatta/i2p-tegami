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

package i2p.tegami.engine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import i2p.tegami.client.ClientException;
import i2p.tegami.client.MessageSummary;
import i2p.tegami.client.Mime;
import i2p.tegami.client.Recipients;
import i2p.tegami.client.MessageSummary.Place;
import i2p.tegami.client.SentMail;
import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.InvalidAddressException;
import i2p.tegami.mailserver.MailBackend;

/**
 * The mail servers' view of the engine (spec 11): one account per identity,
 * with INBOX, Sent and Trash. A received mail is in INBOX or in Trash, not in
 * both: which one is known to the client, so that the web interface and the
 * app show the same. Mail leaves this computer when it is removed from INBOX
 * without going to Trash, or as soon as it is marked as deleted in Trash:
 * mail programs that take it out of there hide it at once, but may say only
 * days later that it is to be removed. UIDs are kept per identity in the
 * encrypted store ({@code imap_<address>}), and so are the marks in Sent.
 */
final class MailGateway implements MailBackend {
    static final String INBOX = "INBOX";
    static final String SENT = "Sent";
    static final String TRASH = "Trash";
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss '+0000'", Locale.ROOT).withZone(ZoneOffset.UTC);

    private final Engine engine;

    MailGateway(Engine engine) {
        this.engine = engine;
    }

    @Override
    public Account login(String user, String password) throws MailException {
        String address;
        try {
            address = engine.mailLogin(user, password);
        } catch (ClientException e) {
            throw new MailException(e.getMessage());
        } catch (IOException | RuntimeException e) {
            throw new MailException("Tegami cannot open its store: " + e.getMessage(), e);
        }
        return address == null ? null : new Acc(address);
    }

    @Override
    public void activity() {
        engine.client().touch();
    }

    private static MailException failed(Exception e) {
        return new MailException(e instanceof ClientException ? e.getMessage() : "Tegami: " + e.getMessage(), e);
    }

    private final class Acc implements Account {
        private final String address; // tg1… without the domain

        Acc(String address) {
            this.address = address;
        }

        @Override
        public String address() {
            return address + "@" + Address.MAIL_DOMAIN;
        }

        @Override
        public List<String> folders() {
            return List.of(INBOX, SENT, TRASH);
        }

        @Override
        public Folder folder(String name) {
            for (String f : folders()) {
                if (f.equalsIgnoreCase(name)) {
                    return new Fold(this, f);
                }
            }
            return null;
        }

        @Override
        public boolean deliverable(String a) {
            try {
                Address.parseMailAddress(a);
                return true;
            } catch (InvalidAddressException e) {
                return false;
            }
        }

        /**
         * Sends what a mail program gives: signed by this identity when the
         * From header names its address, anonymous when there is no From.
         * Another address in From is refused, so that a mail program set up
         * for one identity cannot send as another. If it cannot go to one of
         * the recipients, it goes to none.
         */
        @Override
        public void send(List<String> recipients, byte[] message) throws MailException {
            Map<String, String> h = headers(message);
            String from = h.get("from");
            boolean anonymous = from == null || from.isBlank();
            if (!anonymous) {
                int lt = from.lastIndexOf('<');
                int gt = from.lastIndexOf('>');
                String a = (lt >= 0 && gt > lt ? from.substring(lt + 1, gt) : from).trim();
                if (!a.equalsIgnoreCase(address())) {
                    throw new MailException("From must be " + address() + ", the address you logged in with,"
                            + " or left out for anonymous mail");
                }
            }
            // for the record of sent mail, which is read as plain text
            String subject = Mime.decodeHeader(h.get("subject"));
            try {
                engine.client().sendMessage(anonymous ? null : address, address, Recipients.of(recipients, message),
                        message, subject, !anonymous);
            } catch (IOException | RuntimeException e) {
                throw failed(e);
            }
        }

        /** UID bookkeeping, in the store; read and written under this gateway's lock. */
        @SuppressWarnings("unchecked")
        Map<String, Object> state() throws IOException {
            Map<String, Object> s = engine.imapDocument(address);
            if (!s.containsKey("validity")) {
                s.put("validity", Instant.now().getEpochSecond());
            }
            s.computeIfAbsent("next", k -> new LinkedHashMap<String, Object>());
            s.computeIfAbsent("uids", k -> new LinkedHashMap<String, Object>());
            s.computeIfAbsent("sentDeleted", k -> new ArrayList<Object>());
            s.remove("trash"); // until 0.4.0; the client has taken it over
            s.remove("hidden");
            Map<String, Object> uids = (Map<String, Object>) s.get("uids");
            for (String f : folders()) {
                uids.computeIfAbsent(f, k -> new LinkedHashMap<String, Object>());
            }
            return s;
        }

        void save(Map<String, Object> s) throws IOException {
            engine.client().setDocument(Engine.imapState(address), s);
        }
    }

    /** A mail in a folder; {@code size} is -1 if it is not known yet. */
    private record Item(String id, long received, long size, boolean seen, boolean deleted) {
    }

    private final class Fold implements Folder {
        private final Acc acc;
        private final String name;

        Fold(Acc acc, String name) {
            this.acc = acc;
            this.name = name;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public long uidValidity() {
            synchronized (MailGateway.this) {
                try {
                    // one validity for all folders of the identity, different per folder
                    return ((Number) acc.state().get("validity")).longValue() + acc.folders().indexOf(name);
                } catch (IOException e) {
                    return 1;
                }
            }
        }

        @SuppressWarnings("unchecked")
        @Override
        public long uidNext() {
            synchronized (MailGateway.this) {
                try {
                    Object n = ((Map<String, Object>) acc.state().get("next")).get(name);
                    return n == null ? 1 : ((Number) n).longValue();
                } catch (IOException e) {
                    return 1;
                }
            }
        }

        /** Gives UIDs to the messages that have none in this folder, oldest first, and forgets those gone. */
        @SuppressWarnings("unchecked")
        @Override
        public List<Entry> entries() throws MailException {
            synchronized (MailGateway.this) {
                try {
                    Map<String, Object> s = acc.state();
                    List<Item> items = new ArrayList<>();
                    if (name.equals(SENT)) {
                        List<Object> deleted = (List<Object>) s.get("sentDeleted");
                        for (SentMail r : engine.client().sent()) {
                            // its own mail, and the anonymous mail sent through this account
                            if (acc.address.equals(r.from()) || acc.address.equals(r.via())) {
                                items.add(new Item(r.id(), r.time(), -1, true, deleted.contains(r.id())));
                            }
                        }
                    } else {
                        for (MessageSummary m : engine.client().allMessages(acc.address)) {
                            if (name.equals(TRASH) == (m.place() == Place.TRASH)) {
                                items.add(new Item(m.id(), m.received(), m.size(), m.seen(), m.place() == Place.MARKED));
                            }
                        }
                    }
                    items.sort(Comparator.comparingLong(Item::received));
                    Map<String, Object> uids = (Map<String, Object>) ((Map<String, Object>) s.get("uids")).get(name);
                    Map<String, Object> next = (Map<String, Object>) s.get("next");
                    long n = next.get(name) == null ? 1 : ((Number) next.get(name)).longValue();
                    Set<String> ids = new LinkedHashSet<>();
                    boolean changed = false;
                    List<Entry> out = new ArrayList<>();
                    for (Item m : items) {
                        String id = m.id();
                        ids.add(id);
                        if (!uids.containsKey(id)) {
                            uids.put(id, n++);
                            changed = true;
                        }
                        long size = m.size() >= 0 ? m.size() : content(id).length;
                        out.add(new Entry(((Number) uids.get(id)).longValue(), id, m.received(), size, m.seen(),
                                m.deleted()));
                    }
                    changed |= uids.keySet().retainAll(ids);
                    changed |= name.equals(SENT) && ((List<Object>) s.get("sentDeleted")).retainAll(ids);
                    if (changed || next.get(name) == null) {
                        next.put(name, n);
                        acc.save(s);
                    }
                    out.sort((a, b) -> Long.compare(a.uid(), b.uid()));
                    return out;
                } catch (IOException | RuntimeException e) {
                    throw failed(e);
                }
            }
        }

        @Override
        public byte[] content(String id) throws MailException {
            try {
                if (name.equals(SENT)) {
                    return sentContent(id);
                }
                return engine.client().message(acc.address, id).message();
            } catch (IOException | RuntimeException e) {
                throw failed(e);
            }
        }

        /**
         * A sent mail as it was sent, or its headers alone when its content was
         * not kept; with the blind copies, which only the sender may see.
         */
        private byte[] sentContent(String id) throws IOException {
            byte[] message = engine.client().sentContent(id);
            SentMail r = engine.client().sent(id);
            if (message != null) {
                String bcc = headers(message).containsKey("bcc") ? "" : header(r, "Bcc", SentMail.Kind.BCC);
                return Bytes.concat(bcc.getBytes(StandardCharsets.US_ASCII), message);
            }
            String subject = r.subject() == null ? "" : Mime.encodeHeader(r.subject());
            String text = "From: " + (r.from() == null ? "(anonymous)" : r.from() + "@tegami") + "\r\n"
                    + header(r, "To", SentMail.Kind.TO) + header(r, "Cc", SentMail.Kind.CC)
                    + header(r, "Bcc", SentMail.Kind.BCC)
                    + "Subject: " + subject + "\r\n"
                    + "Date: " + DATE.format(Instant.ofEpochMilli(r.time())) + "\r\n"
                    + "Content-Type: text/plain; charset=utf-8\r\n\r\n"
                    + "(Tegami keeps only the record of this mail, as set in its settings.)\r\n";
            return text.getBytes(StandardCharsets.UTF_8);
        }

        private String header(SentMail r, String name, SentMail.Kind kind) {
            List<String> all = new ArrayList<>();
            for (SentMail.Recipient x : r.recipients()) {
                if (x.kind() == kind) {
                    all.add(x.address() + "@" + Address.MAIL_DOMAIN);
                }
            }
            return all.isEmpty() ? "" : name + ": " + String.join(",\r\n ", all) + "\r\n";
        }

        @Override
        public void setSeen(String id, boolean seen) throws MailException {
            if (name.equals(SENT)) {
                return;
            }
            try {
                engine.client().setSeen(acc.address, id, seen);
            } catch (IOException | RuntimeException e) {
                throw failed(e);
            }
        }

        /** Whether a received message is in this folder now: it may have been moved by the web interface, or the app. */
        private boolean here(Place p) {
            return p != null && name.equals(TRASH) == (p == Place.TRASH);
        }

        @SuppressWarnings("unchecked")
        @Override
        public void setDeleted(String id, boolean deleted) throws MailException {
            synchronized (MailGateway.this) {
                try {
                    if (name.equals(SENT)) {
                        Map<String, Object> s = acc.state();
                        List<Object> all = (List<Object>) s.get("sentDeleted");
                        all.remove(id);
                        if (deleted) {
                            all.add(id);
                        }
                        acc.save(s);
                    } else if (here(engine.client().place(acc.address, id))) {
                        if (name.equals(INBOX)) {
                            engine.client().setPlace(acc.address, id, deleted ? Place.MARKED : Place.INBOX);
                        } else if (deleted) {
                            engine.client().deleteMessage(acc.address, id);
                        }
                    }
                } catch (IOException | RuntimeException e) {
                    throw failed(e);
                }
            }
        }

        @SuppressWarnings("unchecked")
        @Override
        public void expunge(String id) throws MailException {
            synchronized (MailGateway.this) {
                try {
                    if (name.equals(SENT)) {
                        engine.client().deleteSent(id);
                        Map<String, Object> s = acc.state();
                        if (((List<Object>) s.get("sentDeleted")).remove(id)) {
                            acc.save(s);
                        }
                    } else if (engine.client().place(acc.address, id) == Place.MARKED && name.equals(INBOX)) {
                        engine.client().deleteMessage(acc.address, id); // in the trash, it was when it was marked
                    }
                } catch (IOException | RuntimeException e) {
                    throw failed(e);
                }
            }
        }

        /**
         * Copying to the trash is moving there, since a mail is in one place
         * only. A program without MOVE copies, marks the mail as deleted here
         * and expunges it; that finds nothing left to do.
         */
        @SuppressWarnings("unchecked")
        @Override
        public long copyTo(String id, String folder) throws MailException {
            if (!(folder.equals(TRASH) && name.equals(INBOX) || folder.equals(INBOX) && name.equals(TRASH))) {
                return -1;
            }
            synchronized (MailGateway.this) {
                try {
                    boolean moved = !here(engine.client().place(acc.address, id)); // already, elsewhere
                    engine.client().setPlace(acc.address, id, folder.equals(TRASH) ? Place.TRASH : Place.INBOX);
                    Map<String, Object> s = acc.state();
                    Map<String, Object> uids = (Map<String, Object>) ((Map<String, Object>) s.get("uids")).get(folder);
                    Map<String, Object> next = (Map<String, Object>) s.get("next");
                    long n = next.get(folder) == null ? 1 : ((Number) next.get(folder)).longValue();
                    if (moved && uids.get(id) instanceof Number known) {
                        return known.longValue();
                    }
                    uids.put(id, n); // a new UID: the message comes back into that folder
                    next.put(folder, n + 1);
                    acc.save(s);
                    return n;
                } catch (IOException | RuntimeException e) {
                    throw failed(e);
                }
            }
        }

        @Override
        public long append(byte[] message) {
            // the copy a mail program saves of what it sent: Tegami recorded it when it was sent
            return name.equals(SENT) ? 0 : -1;
        }
    }

    /** The unfolded header fields of a message, by lower-case name (the first of each). */
    static Map<String, String> headers(byte[] message) {
        String text = new String(message, StandardCharsets.UTF_8);
        int end = text.indexOf("\r\n\r\n");
        if (end < 0) {
            end = text.indexOf("\n\n");
        }
        String block = end < 0 ? text : text.substring(0, end);
        Map<String, String> out = new LinkedHashMap<>();
        String last = null;
        for (String line : block.split("\r?\n")) {
            if (!line.isEmpty() && (line.charAt(0) == ' ' || line.charAt(0) == '\t') && last != null) {
                out.put(last, out.get(last) + " " + line.trim());
                continue;
            }
            int c = line.indexOf(':');
            if (c > 0) {
                last = line.substring(0, c).trim().toLowerCase(Locale.ROOT);
                if (out.containsKey(last)) {
                    last = null;
                    continue;
                }
                out.put(last, line.substring(c + 1).trim());
            }
        }
        return out;
    }
}
