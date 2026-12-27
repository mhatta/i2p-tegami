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
import i2p.tegami.client.SentMail;
import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.InvalidAddressException;
import i2p.tegami.mailserver.MailBackend;

/**
 * The mail servers' view of the engine (spec 11): one account per identity,
 * with INBOX, Sent and Trash. Trash holds received mail moved there; mail
 * leaves this computer only when it is removed from Trash, or removed from
 * INBOX without going there. UIDs and the Trash are kept per identity in the
 * encrypted store ({@code imap_<address>}).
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
            Map<String, Object> s = engine.document(Engine.imapState(address));
            if (!s.containsKey("validity")) {
                s.put("validity", Instant.now().getEpochSecond());
            }
            s.computeIfAbsent("next", k -> new LinkedHashMap<String, Object>());
            s.computeIfAbsent("uids", k -> new LinkedHashMap<String, Object>());
            s.computeIfAbsent("trash", k -> new ArrayList<Object>());
            s.computeIfAbsent("hidden", k -> new ArrayList<Object>());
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
    private record Item(String id, long received, long size, boolean seen) {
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
                    List<Object> trash = (List<Object>) s.get("trash");
                    List<Object> hidden = (List<Object>) s.get("hidden");
                    List<Item> items = new ArrayList<>();
                    Set<String> present = new LinkedHashSet<>();
                    if (name.equals(SENT)) {
                        for (SentMail r : engine.client().sent()) {
                            // its own mail, and the anonymous mail sent through this account
                            if (acc.address.equals(r.from()) || acc.address.equals(r.via())) {
                                items.add(new Item(r.id(), r.time(), -1, true));
                            }
                        }
                    } else {
                        for (MessageSummary m : engine.client().messages(acc.address)) {
                            String id = m.id();
                            present.add(id);
                            boolean inTrash = trash.contains(id);
                            if (name.equals(INBOX) ? !hidden.contains(id) : inTrash) {
                                items.add(new Item(id, m.received(), m.size(), m.seen()));
                            }
                        }
                        trash.retainAll(present);
                        hidden.retainAll(present);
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
                        out.add(new Entry(((Number) uids.get(id)).longValue(), id, m.received(), size, m.seen()));
                    }
                    changed |= uids.keySet().retainAll(ids);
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

        @SuppressWarnings("unchecked")
        @Override
        public void expunge(String id) throws MailException {
            synchronized (MailGateway.this) {
                try {
                    if (name.equals(SENT)) {
                        engine.client().deleteSent(id);
                        return;
                    }
                    Map<String, Object> s = acc.state();
                    List<Object> trash = (List<Object>) s.get("trash");
                    List<Object> hidden = (List<Object>) s.get("hidden");
                    boolean inTrash = trash.contains(id);
                    boolean inInbox = !hidden.contains(id);
                    if (name.equals(INBOX) && inTrash) {
                        hidden.add(id); // still in Trash
                    } else if (name.equals(TRASH) && inInbox) {
                        trash.remove(id); // still in INBOX
                    } else {
                        engine.client().deleteMessage(acc.address, id);
                        trash.remove(id);
                        hidden.remove(id);
                    }
                    acc.save(s);
                } catch (IOException | RuntimeException e) {
                    throw failed(e);
                }
            }
        }

        @SuppressWarnings("unchecked")
        @Override
        public long copyTo(String id, String folder) throws MailException {
            synchronized (MailGateway.this) {
                try {
                    Map<String, Object> s = acc.state();
                    List<Object> list;
                    if (folder.equals(TRASH) && name.equals(INBOX)) {
                        list = (List<Object>) s.get("trash");
                        if (!list.contains(id)) {
                            list.add(id);
                        }
                    } else if (folder.equals(INBOX) && name.equals(TRASH)) {
                        ((List<Object>) s.get("hidden")).remove(id);
                    } else {
                        return -1;
                    }
                    Map<String, Object> uids = (Map<String, Object>) ((Map<String, Object>) s.get("uids")).get(folder);
                    Map<String, Object> next = (Map<String, Object>) s.get("next");
                    long n = next.get(folder) == null ? 1 : ((Number) next.get(folder)).longValue();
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
