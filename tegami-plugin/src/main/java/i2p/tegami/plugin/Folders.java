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


package i2p.tegami.plugin;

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
 * What the web interface keeps besides the mail itself, as JSON documents in
 * the encrypted {@link LocalStore} (spec 10):
 *
 * <pre>
 * contacts      [{"name": ..., "address": "tg1..."}]
 * seen          ["OWNER_MSID", ...]   messages that were opened
 * sent/ID       one sent mail: from, to, subject, time, status, error, signed, message (Base64)
 * </pre>
 */
final class Folders {
    static final String CONTACTS = "contacts";
    static final String SEEN = "seen";
    static final String SENT = "sent";
    static final String SETTINGS = "settings";

    private final LocalStore store;

    Folders(LocalStore store) {
        this.store = store;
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
        return v instanceof Number n ? n.intValue() : Engine.AUTO_LOCK_DEFAULT_MINUTES;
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

    // ---- mail programs

    /** The IMAP bookkeeping of an identity (UIDs, Trash); see MailGateway. */
    @SuppressWarnings("unchecked")
    synchronized Map<String, Object> imapState(String address) throws IOException {
        return new LinkedHashMap<>((Map<String, Object>) read("imap_" + address, Map.of()));
    }

    synchronized void setImapState(String address, Map<String, Object> state) throws IOException {
        write("imap_" + address, state);
    }

    synchronized void deleteImapState(String address) throws IOException {
        store.delete("imap_" + address);
    }

    /** The application passwords by ID: identity, label, created. */
    @SuppressWarnings("unchecked")
    synchronized Map<String, Object> appPasswords() throws IOException {
        return new LinkedHashMap<>((Map<String, Object>) read("apppw_meta", Map.of()));
    }

    synchronized void setAppPasswords(Map<String, Object> all) throws IOException {
        write("apppw_meta", all);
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
            out.add(String.valueOf(o));
        }
        return out;
    }

    synchronized void setSeen(String key, boolean seen) throws IOException {
        Set<String> s = seen();
        if (seen ? s.add(key) : s.remove(key)) {
            write(SEEN, new ArrayList<>(s));
        }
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
        return o instanceof Map ? (Map<String, Object>) o : null;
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
