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
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import i2p.tegami.core.Identity;
import i2p.tegami.core.ReceivedMessage;
import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.InvalidAddressException;

/**
 * The JSON API under {@code /tegami/api}. Every request except
 * {@code GET /status} must carry the token from {@code /status} in the
 * {@code X-Tegami-Token} header: a page from another origin can neither read
 * it nor set the header without a CORS preflight, which is never answered.
 *
 * <pre>
 * GET  /status                         version, node, mail state, token
 * POST /setup {password}               creates the local store
 * POST /unlock {password}   POST /lock
 * GET  /identities                     POST /identities {name}
 * POST /identities/publish {identity}
 * POST /identities/rename {identity, name}   POST /identities/delete {identity, password}
 * GET  /contacts   POST /contacts {name, address}   POST /contacts/delete {address}
 * GET  /messages?identity=A            summaries, newest first
 * GET  /message?identity=A&amp;id=M        headers, text, attachments
 * GET  /attachment?identity=A&amp;id=M&amp;index=N
 * POST /message/seen {identity, id, seen}   POST /message/delete {identity, id}
 * POST /check                          reads all mailboxes now
 * POST /send {identity?, to, subject, text, signed, attachments: [{name, type, data}]}
 * GET  /sent   GET /sent/message?id=S   POST /sent/retry {id}   POST /sent/delete {id}
 * GET  /sent/attachment?id=S&amp;index=N
 * GET  /mailservers                    SMTP and IMAP ports, certificate fingerprint, error
 * GET  /apppasswords   POST /apppasswords {identity, label} (the password, once)
 * POST /apppasswords/delete {id}
 * GET  /settings   POST /settings {keepSentContent?, forgetOld?, autoLockMinutes?, relays?,
 *     delayDeletions?, confirmDelivery?}
 * A request with {@code background=1} in its query does not count as activity for the auto-lock.
 * </pre>
 */
final class Api {
    static final String JSON = "application/json; charset=UTF-8";
    /** Request bodies: attachments arrive in Base64. */
    static final int MAX_BODY = 40 * 1024 * 1024;

    private final Engine engine;

    Api(Engine engine) {
        this.engine = engine;
    }

    Object[] handle(String method, String path, String query, byte[] body, String token) {
        try {
            if (body != null && body.length > MAX_BODY) {
                throw new ApiException(413, "request too large");
            }
            if (!(method.equals("GET") && path.equals("/status"))) {
                byte[] want = engine.token().getBytes(StandardCharsets.US_ASCII);
                byte[] got = token == null ? new byte[0] : token.getBytes(StandardCharsets.US_ASCII);
                if (!MessageDigest.isEqual(want, got)) {
                    throw new ApiException(403, "missing or wrong token");
                }
            }
            if (method.equals("CHECK")) {
                return ok(Map.of("ok", true)); // the token only, before the body is read
            }
            Map<String, String> q = query(query);
            if (!"1".equals(q.get("background")) && !(method.equals("GET") && path.equals("/status"))) {
                engine.touch(); // what the screen refreshes by itself does not keep the store open
            }
            Object result;
            switch (method + " " + path) {
                case "GET /status" -> {
                    Map<String, Object> s = engine.status();
                    s.put("token", engine.token());
                    result = s;
                }
                case "POST /setup" -> {
                    engine.setup(password(body));
                    result = engine.status();
                }
                case "POST /unlock" -> {
                    engine.unlock(password(body));
                    result = engine.status();
                }
                case "POST /lock" -> {
                    engine.lock();
                    result = engine.status();
                }
                case "GET /identities" -> {
                    List<Object> l = new ArrayList<>();
                    for (Identity id : engine.mail().identities()) {
                        l.add(identity(id));
                    }
                    result = l;
                }
                case "POST /identities" -> {
                    result = identity(engine.createIdentity(name(str(json(body), "name", true))));
                }
                case "POST /identities/rename" -> {
                    Map<String, Object> j = json(body);
                    String name = name(str(j, "name", true));
                    String address = str(j, "identity", true);
                    engine.renameIdentity(address, name);
                    result = identity(engine.identity(address));
                }
                case "POST /identities/delete" -> {
                    Map<String, Object> j = json(body);
                    engine.deleteIdentity(str(j, "identity", true), password(body));
                    result = Map.of("ok", true);
                }
                case "POST /identities/publish" -> {
                    engine.republish(str(json(body), "identity", true));
                    result = Map.of("ok", true);
                }
                case "GET /contacts" -> result = engine.folders().contacts();
                case "POST /contacts" -> {
                    Map<String, Object> j = json(body);
                    String name = str(j, "name", true).strip();
                    String address = address(str(j, "address", true));
                    engine.folders().putContact(name.isEmpty() ? address.substring(0, 12) : name, address);
                    result = engine.folders().contacts();
                }
                case "POST /contacts/delete" -> {
                    engine.folders().deleteContact(str(json(body), "address", true));
                    result = engine.folders().contacts();
                }
                case "GET /messages" -> result = engine.messages(need(q, "identity"));
                case "GET /message" -> result = message(engine.message(need(q, "identity"), need(q, "id")),
                        need(q, "id"));
                case "GET /attachment" -> {
                    ReceivedMessage r = engine.message(need(q, "identity"), need(q, "id"));
                    return attachment(r.message(), need(q, "index"));
                }
                case "POST /message/seen" -> {
                    Map<String, Object> j = json(body);
                    engine.setSeen(str(j, "identity", true), str(j, "id", true), !Boolean.FALSE.equals(j.get("seen")));
                    result = Map.of("ok", true);
                }
                case "POST /message/delete" -> {
                    Map<String, Object> j = json(body);
                    engine.deleteMessage(str(j, "identity", true), str(j, "id", true));
                    result = Map.of("ok", true);
                }
                case "POST /check" -> {
                    engine.check();
                    result = Map.of("ok", true);
                }
                case "POST /send" -> result = Map.of("id", send(json(body)));
                case "GET /sent" -> result = engine.sent();
                case "GET /sent/message" -> {
                    Map<String, Object> rec = engine.folders().sent(id(need(q, "id")));
                    if (rec == null) {
                        throw new ApiException(404, "no such sent mail");
                    }
                    Map<String, Object> m = rec.get("message") instanceof String b64
                            ? message(Base64.getDecoder().decode(b64)) : new LinkedHashMap<>();
                    m.putAll(rec);
                    m.put("kept", m.remove("message") != null);
                    m.put("id", need(q, "id"));
                    result = m;
                }
                case "GET /sent/attachment" -> {
                    Map<String, Object> rec = engine.folders().sent(id(need(q, "id")));
                    if (rec == null) {
                        throw new ApiException(404, "no such sent mail");
                    }
                    if (!(rec.get("message") instanceof String b64)) {
                        throw new ApiException(404, "the content of this mail was not kept");
                    }
                    return attachment(Base64.getDecoder().decode(b64), need(q, "index"));
                }
                case "GET /mailservers" -> result = engine.mailServers();
                case "GET /apppasswords" -> result = engine.appPasswords();
                case "POST /apppasswords" -> {
                    Map<String, Object> j = json(body);
                    String label = str(j, "label", false);
                    label = label == null ? "" : label.trim();
                    if (label.length() > 64) {
                        throw new ApiException(400, "the label is at most 64 characters");
                    }
                    result = engine.createAppPassword(str(j, "identity", true), label);
                }
                case "POST /apppasswords/delete" -> {
                    String id = str(json(body), "id", true);
                    if (!id.matches("[0-9a-f]{16}")) {
                        throw new ApiException(400, "bad id");
                    }
                    engine.deleteAppPassword(id);
                    result = Map.of("ok", true);
                }
                case "GET /settings" -> result = engine.settings();
                case "POST /settings" -> {
                    Map<String, Object> j = json(body);
                    if (j.containsKey("autoLockMinutes")) {
                        if (!(j.get("autoLockMinutes") instanceof Number n) || n.doubleValue() != n.intValue()) {
                            throw new ApiException(400, "autoLockMinutes must be a whole number");
                        }
                        result = engine.setAutoLockMinutes(n.intValue());
                    }
                    if (j.containsKey("relays") || j.containsKey("delayDeletions") || j.containsKey("confirmDelivery")) {
                        result = engine.setPrivacy(j);
                    }
                    if (j.containsKey("keepSentContent")) {
                        if (!(j.get("keepSentContent") instanceof Boolean keep)) {
                            throw new ApiException(400, "keepSentContent must be true or false");
                        }
                        result = engine.setKeepSentContent(keep, Boolean.TRUE.equals(j.get("forgetOld")));
                    } else if (!j.containsKey("autoLockMinutes") && !j.containsKey("relays")
                            && !j.containsKey("delayDeletions") && !j.containsKey("confirmDelivery")) {
                        throw new ApiException(400, "nothing to set");
                    }
                    result = engine.settings();
                }
                case "POST /sent/retry" -> result = Map.of("id", engine.retry(id(str(json(body), "id", true))));
                case "POST /sent/delete" -> {
                    engine.folders().deleteSent(id(str(json(body), "id", true)));
                    result = Map.of("ok", true);
                }
                default -> throw new ApiException(404, "no such API");
            }
            return ok(result);
        } catch (ApiException e) {
            return error(e.status(), e.getMessage());
        } catch (IOException | RuntimeException e) {
            System.getLogger(Api.class.getName()).log(System.Logger.Level.WARNING, "API " + path + " failed", e);
            return error(500, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private String send(Map<String, Object> j) throws IOException {
        String from = str(j, "identity", false);
        if (from != null && from.isEmpty()) {
            from = null;
        }
        List<Mime.Attachment> atts = new ArrayList<>();
        Object a = j.get("attachments");
        if (a instanceof List<?> l) {
            for (Object o : l) {
                if (!(o instanceof Map<?, ?> m)) {
                    throw new ApiException(400, "bad attachment");
                }
                byte[] data;
                try {
                    data = Base64.getDecoder().decode(String.valueOf(m.get("data")));
                } catch (IllegalArgumentException e) {
                    throw new ApiException(400, "attachment data must be Base64");
                }
                atts.add(new Mime.Attachment(String.valueOf(m.get("name")),
                        m.get("type") == null ? null : String.valueOf(m.get("type")), data));
            }
        }
        String subject = str(j, "subject", false);
        String text = str(j, "text", false);
        return engine.send(from, str(j, "to", true), subject == null ? "" : subject, text == null ? "" : text, atts,
                Boolean.TRUE.equals(j.get("signed")));
    }

    /** An identity's name: 1 to 64 characters, trimmed. */
    private static String name(String raw) {
        String name = raw.strip();
        if (name.isEmpty() || name.length() > 64) {
            throw new ApiException(400, "a name of 1 to 64 characters is needed");
        }
        return name;
    }

    private static Map<String, Object> identity(Identity id) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", id.name());
        m.put("address", id.address().toString());
        m.put("mailAddress", id.address() + "@" + Address.MAIL_DOMAIN);
        m.put("published", id.published());
        return m;
    }

    private static Map<String, Object> message(ReceivedMessage r, String id) {
        Map<String, Object> m = message(r.message());
        m.put("id", id);
        m.put("signer", r.signer() == null ? null : r.signer().toString());
        m.put("received", r.received());
        return m;
    }

    private static Map<String, Object> message(byte[] raw) {
        Mime.Parsed p = Mime.parse(raw);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("from", p.from());
        m.put("to", p.to());
        m.put("cc", p.cc());
        m.put("subject", p.subject());
        m.put("date", p.date());
        m.put("text", p.text());
        List<Object> atts = new ArrayList<>();
        for (Mime.AttachmentInfo a : p.attachments()) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("index", a.index());
            x.put("name", a.name());
            x.put("type", a.type());
            x.put("size", a.size());
            atts.add(x);
        }
        m.put("attachments", atts);
        return m;
    }

    private static Object[] attachment(byte[] raw, String index) {
        int i;
        try {
            i = Integer.parseInt(index);
        } catch (NumberFormatException e) {
            throw new ApiException(400, "bad index");
        }
        byte[] data = Mime.attachment(raw, i);
        if (data == null) {
            throw new ApiException(404, "no such attachment");
        }
        String name = "attachment";
        for (Mime.AttachmentInfo a : Mime.parse(raw).attachments()) {
            if (a.index() == i) {
                name = a.name();
            }
        }
        // always a download, never rendered: the content comes from someone else
        return new Object[] {200, "application/octet-stream", data, name};
    }

    private static String address(String s) {
        try {
            return Address.parseMailAddress(s).toString();
        } catch (InvalidAddressException e) {
            throw new ApiException(400, "bad address: " + e.getMessage());
        }
    }

    private static String id(String s) {
        if (s == null || !s.matches("[0-9a-f]{32}")) {
            throw new ApiException(400, "bad id");
        }
        return s;
    }

    private static byte[] password(byte[] body) {
        return str(json(body), "password", true).getBytes(StandardCharsets.UTF_8);
    }

    private static Map<String, Object> json(byte[] body) {
        try {
            return Json.object(body == null ? "" : new String(body, StandardCharsets.UTF_8));
        } catch (Json.ParseException e) {
            throw new ApiException(400, "bad JSON: " + e.getMessage());
        }
    }

    private static String str(Map<String, Object> j, String key, boolean required) {
        Object v = j.get(key);
        if (v == null) {
            if (required) {
                throw new ApiException(400, "missing " + key);
            }
            return null;
        }
        if (!(v instanceof String s)) {
            throw new ApiException(400, key + " must be a string");
        }
        return s;
    }

    private static String need(Map<String, String> q, String key) {
        String v = q.get(key);
        if (v == null) {
            throw new ApiException(400, "missing " + key);
        }
        return v;
    }

    static Map<String, String> query(String query) {
        Map<String, String> m = new LinkedHashMap<>();
        if (query == null || query.isEmpty()) {
            return m;
        }
        for (String kv : query.split("&")) {
            int eq = kv.indexOf('=');
            String k = eq < 0 ? kv : kv.substring(0, eq);
            String v = eq < 0 ? "" : kv.substring(eq + 1);
            try {
                m.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
            } catch (IllegalArgumentException e) {
                throw new ApiException(400, "bad query");
            }
        }
        return m;
    }

    private static Object[] ok(Object result) {
        return new Object[] {200, JSON, Json.write(result).getBytes(StandardCharsets.UTF_8), null};
    }

    private static Object[] error(int status, String message) {
        return new Object[] {status, JSON, Json.write(Map.of("error", String.valueOf(message)))
                .getBytes(StandardCharsets.UTF_8), null};
    }
}
