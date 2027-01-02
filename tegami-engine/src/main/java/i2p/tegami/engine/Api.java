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
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import i2p.tegami.client.ClientException;
import i2p.tegami.client.ContactEntry;
import i2p.tegami.client.Draft;
import i2p.tegami.client.Json;
import i2p.tegami.client.MessageSummary;
import i2p.tegami.client.Mime;
import i2p.tegami.client.PictureData;
import i2p.tegami.client.Recipients;
import i2p.tegami.client.RelayMode;
import i2p.tegami.client.SentMail;
import i2p.tegami.client.Settings;
import i2p.tegami.client.Status;
import i2p.tegami.client.TegamiClient;
import i2p.tegami.core.HeaderFilter;
import i2p.tegami.core.MailClient;
import i2p.tegami.core.Identity;
import i2p.tegami.core.ReceivedMessage;
import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.ReserveCopy;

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
 * GET  /identities/inboxes            {address, unseen, checked}: mail not opened yet, and when all was read last, or 0
 * POST /identities/publish {identity}
 * GET  /identities/qr?identity=A       the QR code of its address: a string of 0 and 1 for each row
 * POST /identities/rename {identity, name}   POST /identities/delete {identity, password}
 * POST /identities/reserve {identity, password}   the copy of its reserve key: {copy, rows}, as text and QR code
 * POST /identities/reserve/check {identity, copy, forget?}   whether that is a copy; forget: erases the key here
 * GET  /identities/reserve/hint        {show}   POST /identities/reserve/hint/seen
 * POST /identities/replace {identity, password, copy?}   replaces its signing key; copy: unless the reserve key is here
 * GET  /identities/correspondents?identity=A   {address, name?} of those who have had signed mail from it
 * POST /identities/tell {identity, to, subject, text}   a signed mail to each of them, at random times within a day
 * POST /identities/recover/address {copy}   {address}: whose copy it is
 * POST /identities/recover {name, copy}   gets that address back with new keys
 * GET  /identities/new                 {name, old, address} of those whose address changed with 0.4.0
 * POST /identities/new/seen            the user knows: that list is empty from now on
 * POST /identities/unwanted {identity, anonymous?, work?}   whether it takes anonymous mail, and the bits
 *     of work it asks of strangers
 * GET  /blocked   POST /blocked {address, blocked}     whose mail is dropped
 * GET  /contacts   POST /contacts {name, address}   POST /contacts/delete {address}
 * GET  /messages?identity=A            summaries of what is in the inbox, newest first
 * GET  /trash?identity=A               and of what is in the trash
 * POST /trash/empty {identity}         deletes that for good
 * POST /message/trash {identity, id}   POST /message/restore {identity, id}   to the trash, and back
 * POST /messages/search {identity, words}   those in which all of the words are found
 * GET  /message?identity=A&amp;id=M        headers, text, attachments
 * GET  /attachment?identity=A&amp;id=M&amp;index=N
 * POST /message/seen {identity, id, seen}   POST /message/delete {identity, id}   (for good)
 * POST /check                          reads all mailboxes now
 * POST /picture {data}                 what a file in Base64 says besides what it shows: {location, other, removable}
 * POST /send {identity?, to, cc, bcc, subject, text, signed, attachments: [{name, type, data}], clean?,
 *     answers: {identity, id}, draft}  to, cc and bcc: an address or a list of them; draft: the ID of
 *     the one that is done with then
 * GET  /drafts                         mail being written, the last saved first
 * POST /drafts {id?, identity?, signed, to, cc, bcc, subject, text, answers}   keeps one, and says its ID
 * POST /drafts/delete {id}
 * POST /sent/search {words}
 * GET  /sent   GET /sent/message?id=S   POST /sent/retry {id}   POST /sent/delete {id}
 * POST /sent/cancel {id}               stops sending it
 * GET  /incoming?identity=A            long mails of which some parts are here: [{id, have, of, last, stalled}]
 * POST /incoming/drop {identity, id}   gives one of them up, and deletes the parts that are here
 * GET  /sent/attachment?id=S&amp;index=N
 * POST /backup {password, move}        everything in one encrypted file; with move, nothing is fetched or sent
 *     here from then on
 * POST /backup/undo                    fetches and sends mail here again
 * POST /restore/file                   the file of a backup, not JSON but as it is; while there is no store yet
 * POST /restore {password}             makes the store of that file, and opens it
 * GET  /mailservers                    SMTP and IMAP ports, certificate fingerprint, error
 * GET  /apppasswords   POST /apppasswords {identity, label} (the password, once)
 * POST /apppasswords/delete {id}
 * GET  /settings   POST /settings {keepSentContent?, forgetOld?, autoLockMinutes?, relays?,
 *     delayDeletions?, confirmDelivery?}
 * A request with {@code background=1} in its query does not count as activity for the auto-lock.
 * </pre>
 *
 * What goes wrong is answered with {@code error}, a text in English, and, if
 * the user can do something about it, with {@code reason}, a
 * {@link ClientException.Reason}, and the number that belongs to it in
 * {@code detail}: the page has a text for each in its language.
 */
final class Api {
    static final String JSON = "application/json; charset=UTF-8";
    private static final String BYTES = "application/octet-stream";
    /** Request bodies: attachments arrive in Base64. */
    static final int MAX_BODY = 40 * 1024 * 1024;

    private final Engine engine;
    private final TegamiClient client;

    Api(Engine engine) {
        this.engine = engine;
        this.client = engine.client();
    }

    /** @param file the body where it is no JSON, else {@code null} */
    Object[] handle(String method, String path, String query, byte[] body, InputStream file, String token) {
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
                client.touch(); // what the screen refreshes by itself does not keep the store open
            }
            Object result;
            switch (method + " " + path) {
                case "GET /status" -> {
                    Map<String, Object> s = status();
                    if (engine.tokenInStatus()) {
                        s.put("token", engine.token());
                    }
                    result = s;
                }
                case "POST /setup" -> {
                    client.setup(password(body));
                    result = status();
                }
                case "POST /unlock" -> {
                    client.unlock(password(body));
                    engine.dropOldAppPasswords();
                    result = status();
                }
                case "POST /lock" -> {
                    client.lock();
                    result = status();
                }
                case "GET /identities" -> {
                    List<Object> l = new ArrayList<>();
                    for (Identity id : client.identities()) {
                        l.add(identity(id));
                    }
                    result = l;
                }
                case "GET /identities/inboxes" -> {
                    List<Object> l = new ArrayList<>();
                    for (Identity id : client.identities()) {
                        String a = id.address().toString();
                        l.add(Map.of("address", a, "unseen", client.unseen(a), "checked", client.lastCheck(a)));
                    }
                    result = l;
                }
                case "POST /identities" -> {
                    result = identity(client.createIdentity(name(str(json(body), "name", true))));
                }
                case "POST /identities/rename" -> {
                    Map<String, Object> j = json(body);
                    String name = name(str(j, "name", true));
                    String address = str(j, "identity", true);
                    client.renameIdentity(address, name);
                    result = identity(client.identity(address));
                }
                case "POST /identities/delete" -> {
                    Map<String, Object> j = json(body);
                    engine.deleteIdentity(str(j, "identity", true), password(body));
                    result = Map.of("ok", true);
                }
                case "POST /identities/publish" -> {
                    client.republish(str(json(body), "identity", true));
                    result = Map.of("ok", true);
                }
                case "GET /identities/qr" -> result = Map.of("rows", List.of(QrCode.of(
                        client.identity(need(q, "identity")).address() + "@" + Address.MAIL_DOMAIN)));
                case "POST /identities/reserve" -> {
                    ReserveCopy c = client.reserveCopy(str(json(body), "identity", true), password(body));
                    result = Map.of("copy", c.grouped(), "rows", List.of(QrCode.of(c.toString())));
                }
                case "POST /identities/reserve/check" -> {
                    Map<String, Object> j = json(body);
                    client.checkReserveCopy(str(j, "identity", true), str(j, "copy", true), Boolean.TRUE.equals(j.get("forget")));
                    result = identity(client.identity(str(j, "identity", true)));
                }
                case "GET /identities/reserve/hint" -> result = Map.of("show", client.reserveHint());
                case "POST /identities/reserve/hint/seen" -> {
                    client.reserveHintSeen();
                    result = Map.of("ok", true);
                }
                case "POST /identities/replace" -> {
                    Map<String, Object> j = json(body);
                    String address = str(j, "identity", true);
                    client.replaceSigningKey(address, password(body), str(j, "copy", false));
                    result = identity(client.identity(address));
                }
                case "GET /identities/correspondents" -> {
                    List<Object> l = new ArrayList<>();
                    for (TegamiClient.Correspondent c : client.correspondents(need(q, "identity"))) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("address", c.address());
                        m.put("name", c.name());
                        l.add(m);
                    }
                    result = l;
                }
                case "POST /identities/tell" -> {
                    Map<String, Object> j = json(body);
                    result = Map.of("id", client.tell(str(j, "identity", true), addresses(j, "to"), str(j, "subject", true),
                            str(j, "text", true)));
                }
                case "POST /identities/recover/address" -> result = Map.of("address",
                        client.addressOf(str(json(body), "copy", true)));
                case "POST /identities/recover" -> {
                    Map<String, Object> j = json(body);
                    result = identity(client.recoverIdentity(name(str(j, "name", true)), str(j, "copy", true)));
                }
                case "GET /identities/new" -> {
                    List<Object> l = new ArrayList<>();
                    for (TegamiClient.NewAddress n : client.newAddresses()) {
                        l.add(Map.of("name", n.name(), "old", n.old(), "address", n.address()));
                    }
                    result = l;
                }
                case "POST /identities/new/seen" -> {
                    client.newAddressesSeen();
                    result = Map.of("ok", true);
                }
                case "POST /identities/unwanted" -> {
                    Map<String, Object> j = json(body);
                    String address = str(j, "identity", true);
                    Boolean anonymous = bool(j, "anonymous");
                    Object work = j.get("work");
                    if (work != null && !(work instanceof Number n && n.doubleValue() == n.intValue())) {
                        throw new ApiException(400, "work must be a whole number");
                    }
                    if (anonymous == null && work == null) {
                        throw new ApiException(400, "nothing to set");
                    }
                    if (work != null) {
                        client.setWork(address, ((Number) work).intValue()); // first: it checks the range
                    }
                    if (anonymous != null) {
                        client.setTakesAnonymous(address, anonymous);
                    }
                    result = identity(client.identity(address));
                }
                case "GET /blocked" -> result = client.blocked();
                case "POST /blocked" -> {
                    Map<String, Object> j = json(body);
                    client.setBlocked(str(j, "address", true), !Boolean.FALSE.equals(bool(j, "blocked")));
                    result = client.blocked();
                }
                case "GET /contacts" -> result = contacts();
                case "POST /contacts" -> {
                    Map<String, Object> j = json(body);
                    client.putContact(str(j, "name", true), str(j, "address", true));
                    result = contacts();
                }
                case "POST /contacts/delete" -> {
                    client.deleteContact(str(json(body), "address", true));
                    result = contacts();
                }
                case "GET /messages" -> {
                    List<Object> l = new ArrayList<>();
                    for (MessageSummary m : client.messages(need(q, "identity"))) {
                        l.add(summary(m));
                    }
                    result = l;
                }
                case "GET /trash" -> {
                    List<Object> l = new ArrayList<>();
                    for (MessageSummary m : client.trash(need(q, "identity"))) {
                        l.add(summary(m));
                    }
                    result = l;
                }
                case "POST /trash/empty" -> {
                    client.emptyTrash(str(json(body), "identity", true));
                    result = Map.of("ok", true);
                }
                case "POST /message/trash", "POST /message/restore" -> {
                    Map<String, Object> j = json(body);
                    client.setPlace(str(j, "identity", true), str(j, "id", true),
                            path.endsWith("trash") ? MessageSummary.Place.TRASH : MessageSummary.Place.INBOX);
                    result = Map.of("ok", true);
                }
                case "POST /messages/search" -> {
                    Map<String, Object> j = json(body);
                    List<Object> l = new ArrayList<>();
                    for (MessageSummary m : client.search(str(j, "identity", true), words(j))) {
                        l.add(summary(m));
                    }
                    result = l;
                }
                case "GET /message" -> {
                    Map<String, Object> m = message(client.message(need(q, "identity"), need(q, "id")), need(q, "id"));
                    m.put("trashed", client.place(need(q, "identity"), need(q, "id")) != MessageSummary.Place.INBOX);
                    result = m;
                }
                case "GET /attachment" -> {
                    ReceivedMessage r = client.message(need(q, "identity"), need(q, "id"));
                    return attachment(r.message(), need(q, "index"));
                }
                case "POST /message/seen" -> {
                    Map<String, Object> j = json(body);
                    client.setSeen(str(j, "identity", true), str(j, "id", true), !Boolean.FALSE.equals(j.get("seen")));
                    result = Map.of("ok", true);
                }
                case "POST /message/delete" -> {
                    Map<String, Object> j = json(body);
                    client.deleteMessage(str(j, "identity", true), str(j, "id", true));
                    result = Map.of("ok", true);
                }
                case "POST /check" -> {
                    client.check();
                    result = Map.of("ok", true);
                }
                case "POST /send" -> {
                    Map<String, Object> j = json(body);
                    String draft = str(j, "draft", false);
                    result = Map.of("id", send(j));
                    if (draft != null) {
                        client.deleteDraft(draft);
                    }
                }
                case "GET /drafts" -> {
                    List<Object> l = new ArrayList<>();
                    for (Draft d : client.drafts()) {
                        l.add(draft(d));
                    }
                    result = l;
                }
                case "POST /drafts" -> result = draft(client.saveDraft(draft(json(body))));
                case "POST /drafts/delete" -> {
                    client.deleteDraft(str(json(body), "id", true));
                    result = Map.of("ok", true);
                }
                case "POST /sent/search" -> {
                    List<Object> l = new ArrayList<>();
                    for (SentMail m : client.searchSent(words(json(body)))) {
                        l.add(sent(m));
                    }
                    result = l;
                }
                case "GET /sent" -> {
                    List<Object> l = new ArrayList<>();
                    for (SentMail m : client.sent()) {
                        l.add(sent(m));
                    }
                    result = l;
                }
                case "GET /sent/message" -> {
                    String id = need(q, "id");
                    SentMail rec = client.sent(id);
                    byte[] raw = client.sentContent(id);
                    Map<String, Object> m = raw == null ? new LinkedHashMap<>() : message(raw);
                    m.putAll(sent(rec));
                    result = m;
                }
                case "POST /picture" -> {
                    PictureData.Found f = PictureData.look(base64(json(body).get("data")));
                    result = Map.of("location", f.location(), "other", f.other(), "removable", f.removable());
                }
                case "GET /sent/attachment" -> {
                    byte[] raw = client.sentContent(need(q, "id"));
                    if (raw == null) {
                        throw new ApiException(404, "the content of this mail was not kept");
                    }
                    return attachment(raw, need(q, "index"));
                }
                case "POST /backup" -> {
                    Map<String, Object> j = json(body);
                    Path made = engine.backup(password(body), Boolean.TRUE.equals(bool(j, "move")));
                    return new Object[] {200, BYTES, made,
                        "tegami-" + LocalDate.now(ZoneId.systemDefault()) + ".tgbk"};
                }
                case "POST /backup/undo" -> {
                    client.useHereAgain();
                    result = status();
                }
                case "POST /restore/file" -> {
                    if (file == null) {
                        throw new ApiException(415, "a file is needed");
                    }
                    engine.takeBackup(file);
                    result = Map.of("ok", true);
                }
                case "POST /restore" -> {
                    engine.restore(password(body));
                    result = status();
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
                case "GET /settings" -> result = settings();
                case "POST /settings" -> {
                    set(json(body));
                    result = settings();
                }
                case "POST /sent/retry" -> result = Map.of("id", client.retry(str(json(body), "id", true)));
                case "POST /sent/cancel" -> {
                    client.cancel(str(json(body), "id", true));
                    result = Map.of("ok", true);
                }
                case "GET /incoming" -> {
                    List<Object> l = new ArrayList<>();
                    for (MailClient.Incoming i : client.incoming(need(q, "identity"))) {
                        l.add(Map.of("id", i.msid().toHex(), "have", i.have(), "of", i.of(), "last", i.last(), "stalled", i.stalled()));
                    }
                    result = l;
                }
                case "POST /incoming/drop" -> {
                    Map<String, Object> j = json(body);
                    client.dropIncoming(str(j, "identity", true), str(j, "id", true));
                    result = Map.of("ok", true);
                }
                case "POST /sent/delete" -> {
                    client.deleteSent(str(json(body), "id", true));
                    result = Map.of("ok", true);
                }
                default -> throw new ApiException(404, "no such API");
            }
            return ok(result);
        } catch (ApiException e) {
            return error(e.status(), Map.of(), e.getMessage());
        } catch (ClientException e) {
            return error(status(e.reason()), Map.of("reason", e.reason().name(), "detail", e.detail()), e.getMessage());
        } catch (IOException | RuntimeException e) {
            Logger.getLogger(Api.class.getName()).log(Level.WARNING, "API " + path + " failed", e);
            return error(500, Map.of(), e.getClass().getSimpleName() + ": " + e.getMessage());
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
                Mime.Attachment one = new Mime.Attachment(String.valueOf(m.get("name")),
                        m.get("type") == null ? null : String.valueOf(m.get("type")), base64(m.get("data")));
                atts.add(Boolean.TRUE.equals(j.get("clean")) ? PictureData.clean(one) : one);
            }
        }
        Recipients to = new Recipients(addresses(j, "to"), addresses(j, "cc"), addresses(j, "bcc"));
        return client.send(from, to, text(j, "subject"), text(j, "text"), atts,
                Boolean.TRUE.equals(j.get("signed")), answers(j));
    }

    private static byte[] base64(Object data) {
        try {
            return Base64.getDecoder().decode(String.valueOf(data));
        } catch (IllegalArgumentException e) {
            throw new ApiException(400, "attachment data must be Base64");
        }
    }

    private static TegamiClient.Answered answers(Map<String, Object> j) {
        return j.get("answers") instanceof Map<?, ?> m
                ? new TegamiClient.Answered(String.valueOf(m.get("identity")), String.valueOf(m.get("id"))) : null;
    }

    private static Draft draft(Map<String, Object> j) {
        return new Draft(str(j, "id", false), 0, text(j, "identity").isEmpty() ? null : text(j, "identity"),
                Boolean.TRUE.equals(j.get("signed")), text(j, "to"), text(j, "cc"), text(j, "bcc"), text(j, "subject"),
                text(j, "text"), answers(j));
    }

    private static Map<String, Object> draft(Draft d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.id());
        m.put("saved", d.saved());
        m.put("identity", d.from());
        m.put("signed", d.signed());
        m.put("to", d.to());
        m.put("cc", d.cc());
        m.put("bcc", d.bcc());
        m.put("subject", d.subject());
        m.put("text", d.text());
        m.put("answers", d.answers() == null ? null
                : Map.of("identity", d.answers().identity(), "id", d.answers().msid()));
        return m;
    }

    private static String text(Map<String, Object> j, String key) {
        String s = str(j, key, false);
        return s == null ? "" : s;
    }

    private static String words(Map<String, Object> j) {
        String w = str(j, "words", true);
        if (w.length() > 200) {
            throw new ApiException(400, "too many words");
        }
        return w;
    }

    /** One address, or a list of them, or none. */
    private static List<String> addresses(Map<String, Object> j, String key) {
        if (!(j.get(key) instanceof List<?> l)) {
            String one = str(j, key, false);
            return one == null ? List.of() : List.of(one);
        }
        List<String> out = new ArrayList<>();
        for (Object o : l) {
            if (!(o instanceof String a)) {
                throw new ApiException(400, key + " must be addresses");
            }
            out.add(a);
        }
        return out;
    }

    /** The HTTP status that says what a client's exception does. */
    static int status(ClientException.Reason r) {
        return switch (r) {
            case PASSWORD_TOO_SHORT, BAD_BACKUP, NEWER_BACKUP, BAD_ID, BAD_ADDRESS, OLD_ADDRESS, COPY_IS_SECRET,
                    BAD_COPY, OTHER_COPY, TOO_MANY_RECIPIENTS, ANONYMOUS_SIGNED, BAD_SETTING -> 400;
            case WRONG_PASSWORD -> 403;
            case NO_SUCH_IDENTITY, NO_SUCH_MESSAGE -> 404;
            case ALREADY_SET_UP, NOT_SET_UP, BUSY, CONTENT_NOT_KEPT, MOVED_AWAY, NO_RESERVE_KEY, ADDRESS_HERE -> 409;
            case TOO_LARGE, TOO_LARGE_FIRST_MAIL -> 413;
            case LOCKED -> 423;
            case TOO_MANY_ATTEMPTS -> 429;
            case NOT_CONNECTED -> 503;
        };
    }

    private Map<String, Object> status() {
        Status c = client.status();
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("version", engine.version());
        Map<String, Object> n = new LinkedHashMap<>();
        n.put("state", c.node().name().toLowerCase(Locale.ROOT));
        n.put("error", c.nodeError());
        if (c.destination() != null) {
            n.put("destination", c.destination());
            n.put("peers", c.peers());
        }
        s.put("node", n);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("initialized", c.initialized());
        m.put("unlocked", c.unlocked());
        m.put("ready", c.ready());
        m.put("checking", c.checking());
        m.put("checkIncomplete", c.checkIncomplete());
        m.put("movedAway", c.movedAway());
        s.put("mail", m);
        s.put("sendRate", engine.sendRate());
        s.put("testAddress", TegamiClient.TEST_ADDRESS);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("mode", c.relays().mode().key());
        r.put("known", c.relays().known());
        r.put("needed", c.relays().needed());
        r.put("inUse", c.relays().inUse());
        r.put("relaying", c.relays().relaying());
        s.put("relays", r);
        return s;
    }

    private Map<String, Object> settings() throws IOException {
        Settings c = client.settings();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("keepSentContent", c.keepSentContent());
        m.put("autoLockMinutes", c.autoLockMinutes());
        m.put("relays", c.relays().key());
        m.put("delayDeletions", c.delayDeletions());
        m.put("confirmDelivery", c.confirmDelivery());
        return m;
    }

    /** Changes the settings given; if one of them is not right, none. */
    private void set(Map<String, Object> j) throws IOException {
        RelayMode relays = RelayMode.of(j.get("relays"));
        if (j.containsKey("relays") && relays == null) {
            throw new ApiException(400, "relays is auto, always or off");
        }
        Boolean delay = bool(j, "delayDeletions");
        Boolean confirm = bool(j, "confirmDelivery");
        Boolean keep = bool(j, "keepSentContent");
        Object minutes = j.get("autoLockMinutes");
        if (j.containsKey("autoLockMinutes")
                && !(minutes instanceof Number n && n.doubleValue() == n.intValue())) {
            throw new ApiException(400, "autoLockMinutes must be a whole number");
        }
        if (relays == null && delay == null && confirm == null && keep == null && minutes == null) {
            throw new ApiException(400, "nothing to set");
        }
        if (minutes != null) {
            client.setAutoLockMinutes(((Number) minutes).intValue()); // first: it checks the range
        }
        if (relays != null) {
            client.setRelays(relays);
        }
        if (delay != null) {
            client.setDelayDeletions(delay);
        }
        if (confirm != null) {
            client.setConfirmDelivery(confirm);
        }
        if (keep != null) {
            client.setKeepSentContent(keep, Boolean.TRUE.equals(j.get("forgetOld")));
        }
    }

    /** A setting that is true or false, or {@code null} if it is not given. */
    private static Boolean bool(Map<String, Object> j, String key) {
        if (!j.containsKey(key)) {
            return null;
        }
        if (!(j.get(key) instanceof Boolean b)) {
            throw new ApiException(400, key + " must be true or false");
        }
        return b;
    }

    private List<Object> contacts() throws IOException {
        List<Object> l = new ArrayList<>();
        for (ContactEntry c : client.contacts()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", c.name());
            m.put("address", c.address());
            m.put("old", c.old());
            l.add(m);
        }
        return l;
    }

    private static Map<String, Object> summary(MessageSummary s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.id());
        m.put("from", s.from());
        m.put("signer", s.signer());
        m.put("subject", s.subject());
        m.put("date", s.date());
        m.put("received", s.received());
        m.put("attachments", s.attachments());
        m.put("size", s.size());
        m.put("seen", s.seen());
        return m;
    }

    /** The record of a sent mail; what is not known yet is left out. */
    private static Map<String, Object> sent(SentMail s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("from", s.from());
        m.put("via", s.via());
        m.put("to", s.to());
        m.put("subject", s.subject());
        m.put("signed", s.signed());
        m.put("time", s.time());
        m.put("status", s.state().name().toLowerCase(Locale.ROOT));
        m.put("error", s.error());
        m.put("delivered", s.delivered());
        for (String k : List.of("via", "error", "delivered")) {
            m.remove(k, null);
        }
        List<Object> to = new ArrayList<>();
        for (SentMail.Recipient r : s.recipients()) {
            to.add(recipient(r));
        }
        m.put("recipients", to);
        m.put("kept", s.kept());
        m.put("id", s.id());
        return m;
    }

    private static Map<String, Object> recipient(SentMail.Recipient r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("address", r.address());
        m.put("kind", r.kind().name().toLowerCase(Locale.ROOT));
        m.put("status", r.state().name().toLowerCase(Locale.ROOT));
        m.put("due", r.due());
        m.put("error", r.error());
        m.put("fragments", r.fragments());
        m.put("privateMailbox", r.privateMailbox());
        m.put("progress", r.progress() == null ? null
                : Map.of("stored", r.progress().stored(), "of", r.progress().of()));
        m.put("delivered", r.delivered());
        m.values().removeIf(java.util.Objects::isNull);
        return m;
    }

    /** An identity's name: 1 to 64 characters, trimmed. */
    private static String name(String raw) {
        String name = raw.strip();
        if (name.isEmpty() || name.length() > 64) {
            throw new ApiException(400, "a name of 1 to 64 characters is needed");
        }
        return name;
    }

    private Map<String, Object> identity(Identity id) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", id.name());
        m.put("address", id.address().toString());
        m.put("mailAddress", id.address() + "@" + Address.MAIL_DOMAIN);
        m.put("published", id.published());
        m.put("oldAddress", id.oldAddress() == null ? null : id.oldAddress().toString());
        m.put("anonymous", client.takesAnonymous(id.address().toString()));
        m.put("work", id.pow());
        m.put("reserve", Map.of("here", id.hasReserveKey(), "copied", id.copied()));
        m.put("replaced", id.replaced());
        m.put("elsewhere", client.replacedElsewhere(id.address().toString()));
        return m;
    }

    private static Map<String, Object> message(ReceivedMessage r, String id) {
        Map<String, Object> m = message(r.message());
        m.put("id", id);
        m.put("signer", r.signer() == null ? null : r.signer().toString());
        m.put("oldSigner", r.signer() != null && r.signer().isOld());
        m.put("received", r.received());
        HeaderFilter.Unproven u = r.signer() != null ? null : HeaderFilter.unproven(r.message());
        m.put("unproven", u == null ? null : Map.of("why", u.why().name(), "address", u.claimed().toString()));
        return m;
    }

    private static Map<String, Object> message(byte[] raw) {
        Mime.Parsed p = Mime.parse(raw);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("from", p.from());
        m.put("to", p.to());
        m.put("cc", p.cc());
        m.put("toAddresses", Mime.addresses(p.to()));
        m.put("ccAddresses", Mime.addresses(p.cc()));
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
        return new Object[] {200, BYTES, data, name};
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

    private static Object[] error(int status, Map<String, Object> more, String message) {
        Map<String, Object> m = new LinkedHashMap<>(more);
        m.put("error", String.valueOf(message));
        return new Object[] {status, JSON, Json.write(m).getBytes(StandardCharsets.UTF_8), null};
    }
}
