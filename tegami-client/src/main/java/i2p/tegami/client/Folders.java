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


package i2p.tegami.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import i2p.tegami.core.LocalStore;
import i2p.tegami.crypto.DecryptionException;

/**
 * What an application keeps besides the mail itself, as JSON documents in
 * the encrypted {@link LocalStore} (spec 10):
 *
 * <pre>
 * contacts      [{"name": ..., "address": "tg1..."}]
 * seen          ["OWNER_MSID", ...]   messages that were opened
 * sent/ID       one sent mail: from, subject, time, signed, message (Base64), and recipients:
 *               for each address, kind, status, due, error and what came of it
 * trash         {trashed, marked: ["OWNER_MSID", ...]}   messages that are not in the inbox (MessageSummary.Place)
 * outbox        ["ID", ...]   sent mail of which copies are still to be sent
 * drafts/ID     mail being written: saved, from, signed, to, cc, bcc, subject, text, answers [address, ID]
 * settings      keepSentContent, autoLockMinutes, relays, delayDeletions, confirmDelivery,
 *               newAddressesSeen, blocked (addresses whose mail is dropped),
 *               noAnonymous (own addresses that take no anonymous mail),
 *               movedAway, renewKeys, renewLater (see TegamiClient.backup and restore)
 * </pre>
 */
final class Folders {
    static final String CONTACTS = "contacts";
    static final String SEEN = "seen";
    static final String TRASH = "trash";
    static final String SENT = "sent";
    static final String OUTBOX = "outbox";
    static final String DRAFTS = "drafts";
    static final String SETTINGS = "settings";

    private final LocalStore store;
    /** The addresses that the user's own identities had until 0.3.0, and those they have now. */
    private Map<String, String> moved = Map.of();

    Folders(LocalStore store) {
        this.store = store;
    }

    /** Records that name an own address of before are read as if they named the one of now. */
    synchronized void setMoved(Map<String, String> oldToNew) {
        moved = Map.copyOf(oldToNew);
    }

    private Object read(String name, Object empty) throws IOException {
        if (!store.exists(name)) {
            return empty;
        }
        try {
            return Json.parse(new String(store.read(name), StandardCharsets.UTF_8));
        } catch (DecryptionException | Json.ParseException e) {
            throw new IOException("cannot read " + name, e);
        }
    }

    private void write(String name, Object value) throws IOException {
        store.write(name, Json.write(value).getBytes(StandardCharsets.UTF_8));
    }

    // ---- settings

    /** Whether the content of sent mail is kept once it is sent (default: yes). */
    @SuppressWarnings("unchecked")
    synchronized boolean keepSentContent() throws IOException {
        Object v = ((Map<String, Object>) read(SETTINGS, Map.of())).get("keepSentContent");
        return !Boolean.FALSE.equals(v);
    }

    @SuppressWarnings("unchecked")
    synchronized void setKeepSentContent(boolean keep) throws IOException {
        Map<String, Object> s = new LinkedHashMap<>((Map<String, Object>) read(SETTINGS, Map.of()));
        s.put("keepSentContent", keep);
        write(SETTINGS, s);
    }

    /** Minutes without activity before the store locks itself; 0 never (default: 30). */
    @SuppressWarnings("unchecked")
    synchronized int autoLockMinutes() throws IOException {
        Object v = ((Map<String, Object>) read(SETTINGS, Map.of())).get("autoLockMinutes");
        return v instanceof Number n ? n.intValue() : TegamiClient.AUTO_LOCK_DEFAULT_MINUTES;
    }

    @SuppressWarnings("unchecked")
    synchronized void setAutoLockMinutes(int minutes) throws IOException {
        Map<String, Object> s = new LinkedHashMap<>((Map<String, Object>) read(SETTINGS, Map.of()));
        s.put("autoLockMinutes", minutes);
        write(SETTINGS, s);
    }

    /** A setting by name, or {@code dflt} if it was never set. */
    @SuppressWarnings("unchecked")
    synchronized Object setting(String name, Object dflt) throws IOException {
        Object v = ((Map<String, Object>) read(SETTINGS, Map.of())).get(name);
        return v == null ? dflt : v;
    }

    @SuppressWarnings("unchecked")
    synchronized void setSetting(String name, Object value) throws IOException {
        Map<String, Object> s = new LinkedHashMap<>((Map<String, Object>) read(SETTINGS, Map.of()));
        s.put(name, value);
        write(SETTINGS, s);
    }

    /** A setting that is a list of addresses, in the order they were added. */
    synchronized Set<String> addresses(String setting) throws IOException {
        Set<String> out = new LinkedHashSet<>();
        for (Object o : (List<?>) setting(setting, List.of())) {
            out.add(String.valueOf(o));
        }
        return out;
    }

    synchronized void setAddress(String setting, String address, boolean there) throws IOException {
        Set<String> all = addresses(setting);
        if (there ? all.add(address) : all.remove(address)) {
            setSetting(setting, new ArrayList<>(all));
        }
    }

    // ---- documents of the application

    synchronized Object document(String name) throws IOException {
        return read(own(name), null);
    }

    /** Writes a document, or deletes it for {@code null}. */
    synchronized void setDocument(String name, Object value) throws IOException {
        if (value == null) {
            store.delete(own(name));
        } else {
            write(own(name), value);
        }
    }

    private static String own(String name) {
        if (name.contains("/") || Set.of(CONTACTS, SEEN, TRASH, SENT, OUTBOX, DRAFTS, SETTINGS, "state").contains(name)) {
            throw new IllegalArgumentException("not a name for an application's document: " + name);
        }
        return name;
    }

    // ---- contacts

    @SuppressWarnings("unchecked")
    synchronized List<Map<String, Object>> contacts() throws IOException {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : (List<Object>) read(CONTACTS, List.of())) {
            if (o instanceof Map) {
                out.add((Map<String, Object>) o);
            }
        }
        return out;
    }

    /** Adds a contact or renames the one with that address. */
    synchronized void putContact(String name, String address) throws IOException {
        List<Map<String, Object>> cs = contacts();
        cs.removeIf(c -> address.equals(c.get("address")));
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("name", name);
        c.put("address", address);
        cs.add(c);
        cs.sort((a, b) -> String.valueOf(a.get("name")).compareToIgnoreCase(String.valueOf(b.get("name"))));
        write(CONTACTS, cs);
    }

    synchronized boolean deleteContact(String address) throws IOException {
        List<Map<String, Object>> cs = contacts();
        boolean removed = cs.removeIf(c -> address.equals(c.get("address")));
        if (removed) {
            write(CONTACTS, cs);
        }
        return removed;
    }

    // ---- seen flags

    @SuppressWarnings("unchecked")
    synchronized Set<String> seen() throws IOException {
        Set<String> out = new LinkedHashSet<>();
        for (Object o : (List<Object>) read(SEEN, List.of())) {
            String key = String.valueOf(o);
            int end = Math.max(0, key.indexOf('_'));
            out.add(moved.getOrDefault(key.substring(0, end), key.substring(0, end)) + key.substring(end));
        }
        return out;
    }

    synchronized void setSeen(String key, boolean seen) throws IOException {
        Set<String> s = seen();
        if (seen ? s.add(key) : s.remove(key)) {
            write(SEEN, new ArrayList<>(s));
        }
    }

    // ---- the trash

    /** The messages that are not in the inbox, or {@code null} if this was never written. */
    synchronized Map<String, MessageSummary.Place> places() throws IOException {
        if (!(read(TRASH, null) instanceof Map<?, ?> m)) {
            return null;
        }
        Map<String, MessageSummary.Place> out = new LinkedHashMap<>();
        for (Object k : (List<?>) m.get("trashed")) {
            out.put((String) k, MessageSummary.Place.TRASH);
        }
        for (Object k : (List<?>) m.get("marked")) {
            out.put((String) k, MessageSummary.Place.MARKED);
        }
        return out;
    }

    synchronized void setPlaces(Map<String, MessageSummary.Place> places) throws IOException {
        List<String> trashed = new ArrayList<>();
        List<String> marked = new ArrayList<>();
        places.forEach((k, p) -> {
            if (p != MessageSummary.Place.INBOX) {
                (p == MessageSummary.Place.TRASH ? trashed : marked).add(k);
            }
        });
        write(TRASH, Map.of("trashed", trashed, "marked", marked));
    }

    synchronized void setPlace(String key, MessageSummary.Place place) throws IOException {
        Map<String, MessageSummary.Place> all = places();
        if (all.getOrDefault(key, MessageSummary.Place.INBOX) != place) {
            all.put(key, place);
            setPlaces(all);
        }
    }

    // ---- drafts

    synchronized List<Draft> drafts() throws IOException {
        List<Draft> out = new ArrayList<>();
        for (String n : store.list(DRAFTS)) {
            if (read(n, null) instanceof Map<?, ?> m) {
                out.add(draft(n.substring(DRAFTS.length() + 1), m));
            }
        }
        return out;
    }

    private Draft draft(String id, Map<?, ?> m) {
        TegamiClient.Answered answers = m.get("answers") instanceof List<?> l && l.size() == 2
                ? new TegamiClient.Answered((String) l.get(0), (String) l.get(1)) : null;
        return new Draft(id, m.get("saved") instanceof Number n ? n.longValue() : 0, (String) m.get("from"),
                Boolean.TRUE.equals(m.get("signed")), text(m, "to"), text(m, "cc"), text(m, "bcc"), text(m, "subject"),
                text(m, "text"), answers);
    }

    private static String text(Map<?, ?> m, String key) {
        return m.get(key) instanceof String s ? s : "";
    }

    synchronized void putDraft(Draft d) throws IOException {
        checkId(d.id());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("saved", d.saved());
        m.put("from", d.from());
        m.put("signed", d.signed());
        m.put("to", d.to());
        m.put("cc", d.cc());
        m.put("bcc", d.bcc());
        m.put("subject", d.subject());
        m.put("text", d.text());
        if (d.answers() != null) {
            m.put("answers", List.of(d.answers().identity(), d.answers().msid()));
        }
        write(DRAFTS + "/" + d.id(), m);
    }

    synchronized void deleteDraft(String id) throws IOException {
        checkId(id);
        store.delete(DRAFTS + "/" + id);
    }

    // ---- sent mail

    synchronized List<String> sentIds() throws IOException {
        List<String> out = new ArrayList<>();
        for (String n : store.list(SENT)) {
            out.add(n.substring(SENT.length() + 1));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    synchronized Map<String, Object> sent(String id) throws IOException {
        checkId(id);
        Object o = read(SENT + "/" + id, null);
        return o instanceof Map ? fromNow(withRecipients((Map<String, Object>) o)) : null;
    }

    private Map<String, Object> fromNow(Map<String, Object> record) {
        for (String k : List.of("from", "via")) {
            if (record.get(k) instanceof String a && moved.containsKey(a)) {
                record.put(k, moved.get(a));
            }
        }
        return record;
    }

    /** What the record of a mail said of its only recipient until 0.3.1. */
    private static final List<String> OF_THE_ONLY_ONE = List.of("status", "error", "fragments", "privateMailbox",
            "confirmKeys", "confirmDvs", "delivered");

    private static Map<String, Object> withRecipients(Map<String, Object> record) {
        if (record.get("recipients") instanceof List<?>) {
            return record;
        }
        Map<String, Object> out = new LinkedHashMap<>(record);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("address", out.remove("to"));
        r.put("kind", "to");
        for (String k : OF_THE_ONLY_ONE) {
            if (out.containsKey(k)) {
                r.put(k, out.remove(k));
            }
        }
        out.put("recipients", new ArrayList<>(List.of(r)));
        return out;
    }

    /** The recipients in a record; changing them changes it. */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> recipients(Map<String, Object> record) {
        return (List<Map<String, Object>>) record.get("recipients");
    }

    synchronized Set<String> outbox() throws IOException {
        Set<String> out = new LinkedHashSet<>();
        for (Object o : (List<?>) read(OUTBOX, List.of())) {
            out.add(String.valueOf(o));
        }
        return out;
    }

    synchronized void setInOutbox(String id, boolean there) throws IOException {
        Set<String> all = outbox();
        if (there ? all.add(id) : all.remove(id)) {
            write(OUTBOX, new ArrayList<>(all));
        }
    }

    synchronized void putSent(String id, Map<String, Object> record) throws IOException {
        checkId(id);
        write(SENT + "/" + id, record);
    }

    synchronized void deleteSent(String id) throws IOException {
        checkId(id);
        store.delete(SENT + "/" + id);
    }

    private static void checkId(String id) {
        if (!id.matches("[0-9a-f]{32}")) {
            throw new IllegalArgumentException("bad id");
        }
    }
}
