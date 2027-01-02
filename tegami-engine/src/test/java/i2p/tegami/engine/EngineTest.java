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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.client.ClientConfig;
import i2p.tegami.client.Json;
import i2p.tegami.core.MailConfig;
import i2p.tegami.crypto.DataLock;
import i2p.tegami.crypto.store.KdfParameters;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.transport.VirtualScheduler;
import i2p.tegami.transport.sim.NetworkConditions;
import i2p.tegami.transport.sim.SimNetwork;

/** The API end to end: two plugins on a simulated network write to each other. */
class EngineTest {
    static final SecureRandom R = new SecureRandom();
    final VirtualScheduler s = new VirtualScheduler(1_797_400_000_000L);
    final SimNetwork net = new SimNetwork(s, NetworkConditions.I2P_LIKE, 11);
    @TempDir
    Path tmp;
    Engine a;
    Engine b;

    static KdfParameters cheap() {
        byte[] salt = new byte[KdfParameters.SALT_SIZE];
        R.nextBytes(salt);
        return new KdfParameters(8, 1, 1, salt);
    }

    Engine engine(String name, String builtins) throws Exception {
        Path nodes = tmp.resolve(name + "-builtins.txt");
        Files.writeString(nodes, builtins);
        return new Engine(new ClientConfig(tmp.resolve(name), nodes, 0, Duration.ofMinutes(5),
                ClientConfig.AutoLock.STORE, EngineTest::cheap, ProtocolParams.DEFAULT, MailConfig.DEFAULT), s, net.addNode());
    }

    @AfterEach
    void close() {
        if (a != null) {
            a.close();
        }
        if (b != null) {
            b.close();
        }
    }

    /** One API call; returns {status, parsed JSON or raw bytes, file name}. */
    static Object[] call(Engine e, String method, String path, String query, Object body, boolean token) {
        String t = null;
        if (token) {
            t = (String) json(e.apply(new Object[] {"GET", "/status", null, null, null})).get("token");
        }
        byte[] b = body == null ? null : Json.write(body).getBytes(StandardCharsets.UTF_8);
        Object[] r = e.apply(new Object[] {method, path, query, b, t});
        Object v = r[1].toString().startsWith("application/json")
                ? parse((byte[]) r[2]) : r[2];
        return new Object[] {r[0], v, r[3]};
    }

    static Object parse(byte[] b) {
        try {
            return Json.parse(new String(b, StandardCharsets.UTF_8));
        } catch (Json.ParseException ex) {
            throw new AssertionError(ex);
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> json(Object[] r) {
        return (Map<String, Object>) parse((byte[]) r[2]);
    }

    /** A successful call's JSON. */
    static Object ok(Engine e, String method, String path, String query, Object body) {
        Object[] r = call(e, method, path, query, body, true);
        assertEquals(200, r[0], () -> "" + r[1]);
        return r[1];
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o) {
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> list(Object o) {
        return (List<Map<String, Object>>) o;
    }

    static Map<String, Object> body(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    void oneEngineOnADirectory() throws Exception {
        a = engine("a", "");
        assertThrows(DataLock.InUseException.class, () -> engine("a", ""));
        a.close();
        a = engine("a", "");
    }

    @SuppressWarnings("unchecked")
    @Test
    void twoPluginsWriteToEachOther() throws Exception {
        a = engine("a", "");
        String destA = Files.readString(tmp.resolve("a/node/destination.txt"));
        b = engine("b", destA);
        assertTrue(s.runUntil(() -> peers(a) > 0 && peers(b) > 0, 600_000), "the two nodes found each other");

        // first run: no store yet
        Map<String, Object> st = map(call(a, "GET", "/status", null, null, false)[1]);
        assertEquals("running", map(st.get("node")).get("state"));
        assertEquals(false, map(st.get("mail")).get("initialized"));
        assertEquals(400, call(a, "POST", "/setup", null, body("password", "short"), true)[0]);
        ok(a, "POST", "/setup", null, body("password", "correct horse"));
        ok(b, "POST", "/setup", null, body("password", "battery staple"));
        assertEquals(409, call(a, "POST", "/setup", null, body("password", "correct horse"), true)[0]);

        Map<String, Object> alice = map(ok(a, "POST", "/identities", null, body("name", "Alice")));
        Map<String, Object> bob = map(ok(b, "POST", "/identities", null, body("name", "Bob")));
        String aliceAddr = (String) alice.get("address");
        assertEquals(List.of(QrCode.of(aliceAddr + "@tegami")),
                map(ok(a, "GET", "/identities/qr", "identity=" + aliceAddr, null)).get("rows"));
        assertEquals(404, call(a, "GET", "/identities/qr", "identity=" + bob.get("address"), null, true)[0]);
        String bobAddr = (String) bob.get("address");
        assertEquals(aliceAddr + "@tegami", alice.get("mailAddress"));
        assertTrue(s.runUntil(() -> published(a) && published(b), 3_600_000), "bundles published");

        // Alice writes to Bob, signed, with an attachment
        byte[] file = new byte[20_000];
        R.nextBytes(file);
        String sentId = (String) map(ok(a, "POST", "/send", null, body("identity", aliceAddr,
                "to", bobAddr + "@tegami", "subject", "手紙", "text", "Hello Bob\nこんにちは", "signed", true,
                "attachments", List.of(body("name", "data.bin", "type", "application/octet-stream",
                        "data", Base64.getEncoder().encodeToString(file)))))).get("id");
        assertEquals("sending", list(ok(a, "GET", "/sent", null, null)).get(0).get("status"),
                () -> "" + ok(a, "GET", "/sent", null, null));
        assertTrue(s.runUntil(() -> "sent".equals(list(ok(a, "GET", "/sent", null, null)).get(0).get("status")),
                3_600_000), () -> "" + ok(a, "GET", "/sent", null, null));
        Map<String, Object> copy = map(ok(a, "GET", "/sent/message", "id=" + sentId, null));
        assertEquals("手紙", copy.get("subject"));
        assertEquals(1, ((List<Object>) copy.get("attachments")).size());
        assertEquals(true, copy.get("kept"));

        // the content of sent mail can be dropped, also from mail already sent
        assertEquals(true, map(ok(a, "GET", "/settings", null, null)).get("keepSentContent"));
        assertEquals(400, call(a, "POST", "/settings", null, body("keepSentContent", "no"), true)[0]);
        assertEquals(false, map(ok(a, "POST", "/settings", null,
                body("keepSentContent", false, "forgetOld", true))).get("keepSentContent"));
        Map<String, Object> bare = map(ok(a, "GET", "/sent/message", "id=" + sentId, null));
        assertEquals(false, bare.get("kept"));
        assertEquals("手紙", bare.get("subject"), "the record stays");
        assertNull(bare.get("text"));
        assertEquals(404, call(a, "GET", "/sent/attachment", "id=" + sentId + "&index=0", null, true)[0]);
        assertEquals(false, list(ok(a, "GET", "/sent", null, null)).get(0).get("kept"));
        String second = (String) map(ok(a, "POST", "/send", null, body("identity", aliceAddr,
                "to", bobAddr + "@tegami", "subject", "two", "text", "not kept", "signed", true))).get("id");
        assertTrue(s.runUntil(() -> "sent".equals(map(ok(a, "GET", "/sent/message", "id=" + second, null))
                .get("status")), 3_600_000), () -> "" + map(ok(a, "GET", "/sent/message", "id=" + second, null)));
        assertEquals(false, map(ok(a, "GET", "/sent/message", "id=" + second, null)).get("kept"),
                "dropped once sent");
        ok(a, "POST", "/settings", null, body("keepSentContent", true));

        // Bob checks and reads it
        ok(b, "POST", "/check", null, body());
        String q = "identity=" + bobAddr;
        assertTrue(s.runUntil(() -> list(ok(b, "GET", "/messages", q, null)).stream()
                .anyMatch(x -> "手紙".equals(x.get("subject"))), 3_600_000));
        Map<String, Object> sum = list(ok(b, "GET", "/messages", q, null)).stream()
                .filter(x -> "手紙".equals(x.get("subject"))).findFirst().orElseThrow();
        assertEquals(aliceAddr, sum.get("signer"));
        assertEquals("手紙", sum.get("subject"));
        assertEquals(false, sum.get("seen"));
        assertEquals(1L, sum.get("attachments"));
        String id = (String) sum.get("id");
        Map<String, Object> m = map(ok(b, "GET", "/message", q + "&id=" + id, null));
        assertEquals("Hello Bob\nこんにちは", m.get("text"));
        assertTrue(((String) m.get("from")).contains("Alice"));
        Object[] att = call(b, "GET", "/attachment", q + "&id=" + id + "&index=0", null, true);
        assertEquals(200, att[0]);
        assertArrayEquals(file, (byte[]) att[1]);
        assertEquals("data.bin", att[2]);
        ok(b, "POST", "/message/seen", null, body("identity", bobAddr, "id", id, "seen", true));
        assertEquals(true, list(ok(b, "GET", "/messages", q, null)).stream()
                .filter(x -> id.equals(x.get("id"))).findFirst().orElseThrow().get("seen"));

        // Bob keeps Alice as a contact and answers; the reply goes to the private mailbox
        ok(b, "POST", "/contacts", null, body("name", "Alice", "address", aliceAddr));
        assertEquals("Alice", list(ok(b, "GET", "/contacts", null, null)).get(0).get("name"));
        ok(b, "POST", "/send", null, body("identity", bobAddr, "to", aliceAddr, "subject", "Re: 手紙",
                "text", "Thanks", "signed", true));
        assertTrue(s.runUntil(() -> "sent".equals(list(ok(b, "GET", "/sent", null, null)).get(0).get("status")),
                3_600_000));
        assertEquals(true, list(list(ok(b, "GET", "/sent", null, null)).get(0).get("recipients")).get(0).get("privateMailbox"));
        ok(a, "POST", "/check", null, body());
        String qa = "identity=" + aliceAddr;
        assertTrue(s.runUntil(() -> !list(ok(a, "GET", "/messages", qa, null)).isEmpty(), 3_600_000));
        assertEquals(bobAddr, list(ok(a, "GET", "/messages", qa, null)).get(0).get("signer"));

        // deleting, locking
        ok(b, "POST", "/message/delete", null, body("identity", bobAddr, "id", id));
        assertTrue(list(ok(b, "GET", "/messages", q, null)).stream().noneMatch(x -> id.equals(x.get("id"))));
        ok(b, "POST", "/lock", null, body());
        assertEquals(423, call(b, "GET", "/messages", q, null, true)[0]);
        assertEquals(403, call(b, "POST", "/unlock", null, body("password", "wrong password"), true)[0]);
        ok(b, "POST", "/unlock", null, body("password", "battery staple"));
        assertEquals("Alice", list(ok(b, "GET", "/contacts", null, null)).get(0).get("name"), "kept encrypted");
    }

    private static long peers(Engine e) {
        Object p = map(map(call(e, "GET", "/status", null, null, false)[1]).get("node")).get("peers");
        return p == null ? 0 : ((Number) p).longValue();
    }

    private static boolean published(Engine e) {
        List<Map<String, Object>> ids = list(ok(e, "GET", "/identities", null, null));
        return !ids.isEmpty() && ((Number) ids.get(0).get("published")).longValue() > 0;
    }

    @Test
    void failedSendCanBeRetried() throws Exception {
        a = engine("a", "");
        ok(a, "POST", "/setup", null, body("password", "correct horse"));
        String alice = (String) map(ok(a, "POST", "/identities", null, body("name", "Alice"))).get("address");
        // a valid address that nobody has published: there is no bundle to encrypt to
        byte[] ah = new byte[32];
        R.nextBytes(ah);
        String nobody = i2p.tegami.crypto.Address.fromHash(ah).toString();
        ok(a, "POST", "/send", null, body("identity", alice, "to", nobody, "text", "x"));
        assertTrue(s.runUntil(() -> "failed".equals(list(ok(a, "GET", "/sent", null, null)).get(0).get("status")),
                3_600_000));
        String id = (String) list(ok(a, "GET", "/sent", null, null)).get(0).get("id");
        assertEquals("no key bundle found for " + nobody, list(ok(a, "GET", "/sent", null, null)).get(0).get("error"));
        s.advance(60_000);
        long retried = s.now();
        assertEquals(id, map(ok(a, "POST", "/sent/retry", null, body("id", id))).get("id"));
        Map<String, Object> rec = list(ok(a, "GET", "/sent", null, null)).get(0);
        assertEquals(retried, ((Number) rec.get("time")).longValue(), "sent again, as the same record");
        assertEquals(1, list(ok(a, "GET", "/sent", null, null)).size());
    }

    @Test
    void aMailBeingSentCanBeStopped() throws Exception {
        a = engine("a", "");
        ok(a, "POST", "/setup", null, body("password", "correct horse"));
        String alice = (String) map(ok(a, "POST", "/identities", null, body("name", "Alice"))).get("address");
        byte[] ah = new byte[32];
        R.nextBytes(ah);
        String nobody = i2p.tegami.crypto.Address.fromHash(ah).toString();
        ok(a, "POST", "/send", null, body("identity", alice, "to", nobody, "text", "x"));
        Map<String, Object> rec = list(ok(a, "GET", "/sent", null, null)).get(0);
        assertEquals("sending", rec.get("status"));
        Map<String, Object> progress = map(map(((List<?>) rec.get("recipients")).get(0)).get("progress"));
        assertEquals(0, ((Number) progress.get("stored")).intValue());
        assertEquals(1, ((Number) progress.get("of")).intValue());
        ok(a, "POST", "/sent/cancel", null, body("id", rec.get("id")));
        rec = list(ok(a, "GET", "/sent", null, null)).get(0);
        assertEquals("failed", rec.get("status"));
        assertEquals("cancelled", rec.get("error"));
        assertNull(map(((List<?>) rec.get("recipients")).get(0)).get("progress"));
        assertEquals(List.of(), ok(a, "GET", "/incoming", "identity=" + alice, null));
    }

    @Test
    void aDraftIsGoneOnceItIsSent() throws Exception {
        a = engine("a", "");
        ok(a, "POST", "/setup", null, body("password", "correct horse"));
        String alice = (String) map(ok(a, "POST", "/identities", null, body("name", "Alice"))).get("address");
        Map<String, Object> d = map(ok(a, "POST", "/drafts", null, body("identity", alice, "signed", true, "to", "tg1",
                "subject", "予定", "text", "x", "answers", body("identity", alice, "id", "00"))));
        assertEquals(List.of(d), list(ok(a, "GET", "/drafts", null, null)));
        assertEquals(body("identity", alice, "id", "00"), d.get("answers"));
        String id = (String) d.get("id");
        assertEquals("tg1", d.get("to"));
        Object[] r = call(a, "POST", "/send", null, body("identity", alice, "to", "tg1", "text", "x", "draft", id), true);
        assertEquals(400, r[0]);
        assertEquals("BAD_ADDRESS", map(r[1]).get("reason"));
        assertEquals(1, list(ok(a, "GET", "/drafts", null, null)).size(), "not sent, so it stays");
        ok(a, "POST", "/send", null, body("identity", alice, "to", alice, "text", "x", "subject", "予定", "draft", id));
        assertEquals(List.of(), list(ok(a, "GET", "/drafts", null, null)));
        assertEquals(1, list(ok(a, "POST", "/sent/search", null, body("words", "予"))).size());
        assertEquals(0, list(ok(a, "POST", "/sent/search", null, body("words", "予 y"))).size());
        assertEquals(0, list(ok(a, "POST", "/messages/search", null, body("identity", alice, "words", "予"))).size());
        assertEquals(400, call(a, "POST", "/sent/search", null, body("words", "x".repeat(201)), true)[0]);
        d = map(ok(a, "POST", "/drafts", null, body("text", "y")));
        ok(a, "POST", "/drafts/delete", null, body("id", d.get("id")));
        ok(a, "POST", "/lock", null, body());
        assertEquals(423, call(a, "POST", "/drafts", null, body("text", "y"), true)[0]);
    }

    /** The page asks what a picture says, and the box under it decides whether that goes along. */
    @Test
    void whatAPictureSaysIsTakenOutIfWanted() throws Exception {
        a = engine("a", "");
        ok(a, "POST", "/setup", null, body("password", "correct horse"));
        String alice = (String) map(ok(a, "POST", "/identities", null, body("name", "Alice"))).get("address");
        byte[] picture = Files.readAllBytes(Path.of("../tegami-client/src/test/resources/pictures/gps.jpg"));
        String data = Base64.getEncoder().encodeToString(picture);
        assertEquals(Map.of("location", true, "other", true, "removable", true), ok(a, "POST", "/picture", null, body("data", data)));
        assertEquals(Map.of("location", false, "other", false, "removable", true), ok(a, "POST", "/picture", null, body("data", "QUJD")));
        assertEquals(400, call(a, "POST", "/picture", null, body("data", "?"), true)[0]);
        for (boolean clean : new boolean[] {true, false}) {
            String id = (String) map(ok(a, "POST", "/send", null, body("identity", alice, "to", alice + "@tegami", "subject", "s", "text", "t",
                    "signed", true, "attachments", List.of(body("name", "a.jpg", "type", "image/jpeg", "data", data)), "clean", clean))).get("id");
            byte[] sent = (byte[]) call(a, "GET", "/sent/attachment", "id=" + id + "&index=0", null, true)[1];
            assertEquals(!clean, java.util.Arrays.equals(picture, sent));
            assertEquals(!clean, i2p.tegami.client.PictureData.look(sent).any());
        }
    }

    /** What the page shows beside each address. Nobody writes here: that mail counts is tested with the client. */
    @Test
    void eachInboxSaysWhenItWasRead() throws Exception {
        a = engine("a", "");
        ok(a, "POST", "/setup", null, body("password", "correct horse"));
        String alice = (String) map(ok(a, "POST", "/identities", null, body("name", "Alice"))).get("address");
        assertEquals(List.of(Map.of("address", alice, "unseen", 0L, "checked", 0L)), ok(a, "GET", "/identities/inboxes", "background=1", null));
        String test = (String) map(ok(a, "GET", "/status", null, null)).get("testAddress");
        assertEquals(test, i2p.tegami.crypto.Address.parse(test).toString(), "without a slip of the pen");
    }

    @Test
    void aBackupIsRestoredInAnotherEngine() throws Exception {
        a = engine("a", "");
        Files.write(tmp.resolve("a/backup-1.tmp"), new byte[1]);
        a.close();
        a = engine("a", "");
        assertFalse(Files.exists(tmp.resolve("a/backup-1.tmp")), "of a program that was stopped");
        ok(a, "POST", "/setup", null, body("password", "correct horse"));
        String alice = (String) map(ok(a, "POST", "/identities", null, body("name", "Alice"))).get("address");
        ok(a, "POST", "/apppasswords", null, body("identity", alice, "label", "Thunderbird"));
        a.client().setDocument("draft", body("from", alice, "to", "x", "cc", "", "bcc", "", "answers", List.of(),
                "subject", "from the phone", "text", "y", "signed", true, "attachments", List.of()));
        a.client().setDocument(Engine.imapState(alice), body("validity", 1_700_000_000L, "next", body("INBOX", 7L)));
        assertEquals(403, call(a, "POST", "/backup", null, body("password", "wrong one"), true)[0]);
        assertEquals(400, call(a, "POST", "/backup", null, body("password", "correct horse", "move", "yes"), true)[0]);
        Object[] r = call(a, "POST", "/backup", null, body("password", "correct horse", "move", true), true);
        assertEquals(200, r[0]);
        assertTrue(((String) r[2]).matches("tegami-\\d{4}-\\d\\d-\\d\\d\\.tgbk"), (String) r[2]);
        byte[] file = Files.readAllBytes((Path) r[1]);
        assertEquals(true, mail(a).get("movedAway"));
        assertEquals("MOVED_AWAY", map(call(a, "POST", "/send", null, body("identity", alice, "to", alice, "text", "x"),
                true)[1]).get("reason"));

        b = engine("b", "");
        String token = b.token();
        assertEquals(400, call(b, "POST", "/restore", null, body("password", "correct horse"), true)[0], "no file yet");
        assertEquals(403, b.apply(new Object[] {"POST", "/restore/file", null, new java.io.ByteArrayInputStream(file), null})[0]);
        assertEquals(200, b.apply(new Object[] {"POST", "/restore/file", null, new java.io.ByteArrayInputStream(file), token})[0]);
        r = call(b, "POST", "/restore", null, body("password", "not this one"), true);
        assertEquals("WRONG_PASSWORD", map(r[1]).get("reason"));
        ok(b, "POST", "/restore", null, body("password", "correct horse"));
        assertFalse(Files.exists(tmp.resolve("b/restore.tmp")));
        assertEquals(false, mail(b).get("movedAway"));
        assertEquals(alice, list(ok(b, "GET", "/identities", null, null)).get(0).get("address"));
        assertEquals(List.of(), list(ok(b, "GET", "/apppasswords", null, null)), "they open the other store only");
        assertEquals("from the phone", list(ok(b, "GET", "/drafts", null, null)).get(0).get("subject"));
        // the numbers of mail begin at 7 here, but a mail program may have seen more before
        assertTrue(((Number) b.imapDocument(alice).get("validity")).longValue() > 1_700_000_002L);
        assertEquals(409, b.apply(new Object[] {"POST", "/restore/file", null, new java.io.ByteArrayInputStream(file), token})[0]);

        ok(a, "POST", "/backup/undo", null, body());
        assertEquals(false, mail(a).get("movedAway"));
        assertEquals(1, list(ok(a, "GET", "/apppasswords", null, null)).size());
    }

    /** Too large for the mailbox: refused at once, with a reason, and nothing recorded. */
    @Test
    void tooLargeIsRefusedAtOnce() throws Exception {
        a = engine("a", "");
        ok(a, "POST", "/setup", null, body("password", "correct horse"));
        String alice = (String) map(ok(a, "POST", "/identities", null, body("name", "Alice"))).get("address");
        byte[] ah = new byte[32];
        R.nextBytes(ah);
        String bob = i2p.tegami.crypto.Address.fromHash(ah).toString();
        byte[] file = new byte[300_000];
        R.nextBytes(file);
        Object[] r = call(a, "POST", "/send", null, body("identity", alice, "to", bob, "text", "x", "signed", true,
                "attachments", List.of(body("name", "big.bin", "data", Base64.getEncoder().encodeToString(file)))),
                true);
        assertEquals(413, r[0]);
        String error = (String) map(r[1]).get("error");
        assertTrue(error.startsWith("Too large for a first mail to this address"), error);
        assertTrue(error.contains("at most 16"), error);
        assertTrue(list(ok(a, "GET", "/sent", null, null)).isEmpty(), "no sent record");
    }

    @Test
    void identitiesAreRenamedAndDeletedThroughTheApi() throws Exception {
        a = engine("a", "");
        ok(a, "POST", "/setup", null, body("password", "correct horse"));
        String alice = (String) map(ok(a, "POST", "/identities", null, body("name", "Alice"))).get("address");
        String work = (String) map(ok(a, "POST", "/identities", null, body("name", "Work"))).get("address");

        assertEquals("Alice H.", map(ok(a, "POST", "/identities/rename", null,
                body("identity", alice, "name", "  Alice H. "))).get("name"));
        assertEquals(400, call(a, "POST", "/identities/rename", null, body("identity", alice, "name", " "), true)[0]);
        assertEquals(404, call(a, "POST", "/identities/rename", null, body("identity", "tg1nothing", "name", "x"),
                true)[0]);

        assertEquals(403, call(a, "POST", "/identities/delete", null, body("identity", work, "password", "wrong one"),
                true)[0], "deleting asks for the password again");
        ok(a, "POST", "/identities/delete", null, body("identity", work, "password", "correct horse"));
        List<Map<String, Object>> ids = list(ok(a, "GET", "/identities", null, null));
        assertEquals(1, ids.size());
        assertEquals("Alice H.", ids.get(0).get("name"));
        assertEquals(404, call(a, "GET", "/messages", "identity=" + work, null, true)[0]);
        assertEquals(404, call(a, "POST", "/identities/delete", null, body("identity", work, "password",
                "correct horse"), true)[0]);

        // the new name is kept across a lock
        ok(a, "POST", "/lock", null, null);
        ok(a, "POST", "/unlock", null, body("password", "correct horse"));
        assertEquals("Alice H.", list(ok(a, "GET", "/identities", null, null)).get(0).get("name"));
    }

    @Test
    void theReserveKeyIsWrittenDownThroughTheApi() throws Exception {
        a = engine("a", "");
        ok(a, "POST", "/setup", null, body("password", "correct horse"));
        String alice = (String) map(ok(a, "POST", "/identities", null, body("name", "Alice"))).get("address");
        String work = (String) map(ok(a, "POST", "/identities", null, body("name", "Work"))).get("address");
        assertEquals(false, map(ok(a, "GET", "/identities/reserve/hint", null, null)).get("show"), "not on the first day");

        assertEquals(403, call(a, "POST", "/identities/reserve", null, body("identity", alice, "password", "wrong one"), true)[0]);
        Map<String, Object> c = map(ok(a, "POST", "/identities/reserve", null, body("identity", alice, "password", "correct horse")));
        String copy = (String) c.get("copy");
        assertTrue(copy.startsWith("tgk1 "), copy.substring(0, 5));
        assertEquals(45, ((List<?>) c.get("rows")).size(), "version 7, which a phone reads from paper");
        Map<String, Object> reserve = map(list(ok(a, "GET", "/identities", null, null)).get(0).get("reserve"));
        assertEquals(true, reserve.get("here"));
        assertEquals(0L, ((Number) reserve.get("copied")).longValue(), "shown is not written down");

        String wrong = copy.substring(0, copy.length() - 1) + (copy.endsWith("a") ? "b" : "a");
        for (Map<String, Object> bad : List.of(body("identity", alice, "copy", wrong, "forget", true),
                body("identity", work, "copy", copy, "forget", true), body("identity", alice, "copy", alice))) {
            assertEquals(400, call(a, "POST", "/identities/reserve/check", null, bad, true)[0]);
        }
        reserve = map(map(ok(a, "POST", "/identities/reserve/check", null,
                body("identity", alice, "copy", copy.toUpperCase(java.util.Locale.ROOT)))).get("reserve"));
        assertEquals(true, reserve.get("here"));
        assertTrue(((Number) reserve.get("copied")).longValue() > 0);
        reserve = map(map(ok(a, "POST", "/identities/reserve/check", null, body("identity", alice, "copy", copy, "forget", true)))
                .get("reserve"));
        assertEquals(false, reserve.get("here"));
        assertEquals(409, call(a, "POST", "/identities/reserve", null, body("identity", alice, "password", "correct horse"), true)[0]);
        ok(a, "POST", "/identities/reserve/check", null, body("identity", alice, "copy", copy));

        // a secret typed where an address belongs goes nowhere
        Object[] r = call(a, "POST", "/blocked", null, body("address", copy.replace(" ", ""), "blocked", true), true);
        assertEquals(400, r[0]);
        assertEquals("COPY_IS_SECRET", map(r[1]).get("reason"));

        ok(a, "POST", "/lock", null, null);
        assertEquals(423, call(a, "POST", "/identities/reserve/check", null, body("identity", alice, "copy", copy), true)[0]);
    }

    @Test
    void aKeyIsReplacedAndAnAddressBroughtBackThroughTheApi() throws Exception {
        a = engine("a", "");
        ok(a, "POST", "/setup", null, body("password", "correct horse"));
        Map<String, Object> id = map(ok(a, "POST", "/identities", null, body("name", "Alice")));
        String alice = (String) id.get("address");
        assertEquals(0L, ((Number) id.get("replaced")).longValue());
        assertEquals(false, id.get("elsewhere"));
        String copy = (String) map(ok(a, "POST", "/identities/reserve", null,
                body("identity", alice, "password", "correct horse"))).get("copy");
        assertEquals(403, call(a, "POST", "/identities/replace", null, body("identity", alice, "password", "wrong one"), true)[0]);
        id = map(ok(a, "POST", "/identities/replace", null, body("identity", alice, "password", "correct horse")));
        assertEquals(alice, id.get("address"));
        assertTrue(((Number) id.get("replaced")).longValue() > 0);
        assertEquals(List.of(), ok(a, "GET", "/identities/correspondents", "identity=" + alice, null));
        assertEquals(400, call(a, "POST", "/identities/tell", null, body("identity", alice, "to", List.of(), "subject", "s",
                "text", "t"), true)[0]);

        assertEquals(alice, map(ok(a, "POST", "/identities/recover/address", null, body("copy", copy))).get("address"));
        Object[] r = call(a, "POST", "/identities/recover", null, body("copy", copy, "name", "x"), true);
        assertEquals(409, r[0]);
        assertEquals("ADDRESS_HERE", map(r[1]).get("reason"));
        assertEquals(400, call(a, "POST", "/identities/recover", null, body("copy", "tgk1", "name", "x"), true)[0]);
        ok(a, "POST", "/identities/delete", null, body("identity", alice, "password", "correct horse"));
        id = map(ok(a, "POST", "/identities/recover", null, body("copy", copy, "name", "Alice again")));
        assertEquals(alice, id.get("address"));
        assertEquals("Alice again", list(ok(a, "GET", "/identities", null, null)).get(0).get("name"));
        ok(a, "POST", "/lock", null, null);
        assertEquals(423, call(a, "POST", "/identities/replace", null,
                body("identity", alice, "password", "correct horse"), true)[0]);
    }

    @Test
    void unwantedMailThroughTheApi() throws Exception {
        a = engine("a", "");
        ok(a, "POST", "/setup", null, body("password", "correct horse"));
        String alice = (String) map(ok(a, "POST", "/identities", null, body("name", "Alice"))).get("address");
        Map<String, Object> id = list(ok(a, "GET", "/identities", null, null)).get(0);
        assertEquals(true, id.get("anonymous"));
        assertEquals(16, ((Number) id.get("work")).intValue());

        id = map(ok(a, "POST", "/identities/unwanted", null, body("identity", alice, "anonymous", false, "work", 20)));
        assertEquals(false, id.get("anonymous"));
        assertEquals(20, ((Number) id.get("work")).intValue());
        for (Map<String, Object> bad : List.of(body("identity", alice), body("identity", alice, "work", 21),
                body("identity", alice, "work", 16.5), body("identity", alice, "anonymous", "no"),
                body("identity", alice, "work", 12, "anonymous", true))) {
            assertEquals(400, call(a, "POST", "/identities/unwanted", null, bad, true)[0], () -> "" + bad);
        }
        assertEquals(id, list(ok(a, "GET", "/identities", null, null)).get(0));

        byte[] ah = new byte[32];
        R.nextBytes(ah);
        String x = i2p.tegami.crypto.Address.fromHash(ah).toString();
        assertEquals(List.of(), ok(a, "GET", "/blocked", null, null));
        assertEquals(List.of(x), ok(a, "POST", "/blocked", null, body("address", x + "@tegami", "blocked", true)));
        assertEquals(400, call(a, "POST", "/blocked", null, body("address", "x"), true)[0]);
        assertEquals(400, call(a, "POST", "/blocked", null, body("address", x, "blocked", "no"), true)[0]);
        assertEquals(List.of(x), ok(a, "GET", "/blocked", null, null));
        assertEquals(List.of(), ok(a, "POST", "/blocked", null, body("address", x, "blocked", false)));
    }

    @Test
    void theApiWantsTheToken() throws Exception {
        a = engine("a", "");
        assertEquals(200, call(a, "GET", "/status", null, null, false)[0]);
        assertEquals(403, call(a, "POST", "/setup", null, body("password", "correct horse"), false)[0]);
        assertEquals(403, call(a, "GET", "/identities", null, null, false)[0]);
        Object[] wrong = a.apply(new Object[] {"GET", "/contacts", null, null, "0".repeat(32)});
        assertEquals(403, wrong[0]);
        assertEquals(423, call(a, "GET", "/contacts", null, null, true)[0], "locked before setup");
        assertEquals(404, call(a, "GET", "/nothing", null, null, true)[0]);
        assertEquals(400, call(a, "POST", "/unlock", null, "not an object", true)[0]);
        ok(a, "POST", "/setup", null, body("password", "correct horse"));
        assertEquals(400, call(a, "POST", "/contacts", null, body("name", "x", "address", "nonsense"), true)[0]);
        assertEquals(400, call(a, "GET", "/sent/message", "id=../../state", null, true)[0]);
        assertNull(map(call(a, "GET", "/status", null, null, false)[1]).get("error"));
        assertFalse(json(a.apply(new Object[] {"GET", "/status", null, null, null})).containsKey("password"));
    }

    @Test
    void theStoreLocksItselfWhenIdleAndWrongPasswordsSlowDown() throws Exception {
        // M1 and L2 of the M6 audit
        a = engine("a", "");
        ok(a, "POST", "/setup", null, body("password", "correct horse"));
        assertEquals(30, ((Number) map(ok(a, "GET", "/settings", null, null)).get("autoLockMinutes")).intValue());
        assertEquals(400, call(a, "POST", "/settings", null, body("autoLockMinutes", 2), true)[0]);
        ok(a, "POST", "/settings", null, body("autoLockMinutes", 5));
        s.advance(4 * 60_000);
        ok(a, "GET", "/settings", "background=1", null); // the page refreshing itself
        s.advance(2 * 60_000);
        assertEquals(false, mail(a).get("unlocked"), "locked after 5 minutes without use");

        for (int i = 0; i < 3; i++) {
            assertEquals(403, call(a, "POST", "/unlock", null, body("password", "wrong horse"), true)[0]);
        }
        assertEquals(429, call(a, "POST", "/unlock", null, body("password", "correct horse"), true)[0],
                "even the right password waits after three wrong ones");
        s.advance(1000);
        ok(a, "POST", "/unlock", null, body("password", "correct horse"));
        assertEquals(true, mail(a).get("unlocked"));
        ok(a, "POST", "/settings", null, body("autoLockMinutes", 0));
        s.advance(120 * 60_000);
        assertEquals(true, mail(a).get("unlocked"), "0 never locks");
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> mail(Engine e) {
        return (Map<String, Object>) json(e.apply(new Object[] {"GET", "/status", null, null, null})).get("mail");
    }

    @Test
    void mailProgramsSendAndReadThroughSmtpAndImap() throws Exception {
        // M8: an application password, SMTP to send, IMAP to read, Trash
        a = engine("a", "");
        String destA = Files.readString(tmp.resolve("a/node/destination.txt"));
        b = engine("b", destA);
        assertTrue(s.runUntil(() -> peers(a) > 0 && peers(b) > 0, 600_000));
        ok(a, "POST", "/setup", null, body("password", "correct horse"));
        ok(b, "POST", "/setup", null, body("password", "battery staple"));
        String alice = (String) map(ok(a, "POST", "/identities", null, body("name", "Alice"))).get("address");
        String bob = (String) map(ok(b, "POST", "/identities", null, body("name", "Bob"))).get("address");
        assertTrue(s.runUntil(() -> published(a) && published(b), 3_600_000));
        a.startMailServers(-1, -1);
        b.startMailServers(-1, -1);
        Map<String, Object> servers = map(ok(a, "GET", "/mailservers", null, null));
        assertEquals(95, ((String) servers.get("fingerprint")).length());
        String pwA = (String) map(ok(a, "POST", "/apppasswords", null, body("identity", alice, "label", "TB")))
                .get("password");
        assertEquals(1, list(ok(a, "GET", "/apppasswords", null, null)).size());
        ok(a, "POST", "/settings", null, body("keepSentContent", false));
        ok(a, "POST", "/lock", null, body());

        Line smtp = new Line(((Number) servers.get("smtpPort")).intValue());
        smtp.expect("220");
        smtp.say("EHLO tb").until("250 ");
        smtp.say("STARTTLS").expect("220");
        smtp.tls();
        smtp.say("EHLO tb").until("250 ");
        smtp.say("AUTH PLAIN " + java.util.Base64.getEncoder().encodeToString(
                ("\0" + alice + "@tegami\0" + pwA.toUpperCase(java.util.Locale.ROOT)).getBytes(StandardCharsets.UTF_8)))
                .expect("235");
        assertEquals(true, mail(a).get("unlocked"), "the application password opened the store");
        smtp.say("MAIL FROM:<" + alice + "@tegami>").expect("250");
        smtp.say("RCPT TO:<" + bob + "@tegami>").expect("250");
        smtp.say("DATA").expect("354");
        smtp.say("From: Someone Else <tg1other@tegami>\r\nSubject: x\r\n\r\nno\r\n.").expect("554");
        smtp.say("MAIL FROM:<" + alice + "@tegami>").expect("250");
        smtp.say("RCPT TO:<" + bob + "@tegami>").expect("250");
        smtp.say("RCPT TO:<" + alice + "@tegami>").expect("250"); // which the headers do not name
        smtp.say("DATA").expect("354");
        smtp.say("From: Alice <" + alice + "@tegami>\r\nTo: " + bob + "@tegami\r\n"
                + "Subject: =?UTF-8?B?UmU6IOOBpuOBmeOBqA==?=\r\n =?UTF-8?Q?=E3=81=AE?= via SMTP\r\n"
                + "User-Agent: Thunderbird\r\n\r\nHello from a mail program.\r\n.").expect("250");
        smtp.say("QUIT").expect("221");
        assertEquals("Re: てすとの via SMTP", list(ok(a, "GET", "/sent", null, null)).get(0).get("subject"),
                "readable in the list of sent mail");
        assertTrue(s.runUntil(() -> "sent".equals(list(ok(a, "GET", "/sent", null, null)).get(0).get("status")),
                3_600_000));
        Line sent = new Line(((Number) servers.get("imapPort")).intValue());
        sent.expect("* OK");
        sent.say("1 STARTTLS").expect("1 OK");
        sent.tls();
        assertTrue(sent.say("2 LOGIN " + alice + "@tegami " + pwA).until("2 ").contains("2 OK"));
        assertTrue(sent.say("3 SELECT Sent").until("3 ").contains("* 1 EXISTS"));
        String record = sent.say("4 FETCH 1 (BODY[])").until("4 ");
        assertTrue(record.contains("keeps only the record") && record.contains("Subject: =?UTF-8?B?"), record);
        assertTrue(record.contains("To: " + bob + "@tegami") && record.contains("Bcc: " + alice + "@tegami"), record);
        sent.say("5 LOGOUT").until("5 ");

        ok(b, "POST", "/check", null, body());
        String qb = "identity=" + bob;
        assertTrue(s.runUntil(() -> !list(ok(b, "GET", "/messages", qb, null)).isEmpty(), 3_600_000));
        String pwB = (String) map(ok(b, "POST", "/apppasswords", null, body("identity", bob))).get("password");
        Line imap = new Line(((Number) map(ok(b, "GET", "/mailservers", null, null)).get("imapPort")).intValue());
        imap.expect("* OK");
        imap.say("1 STARTTLS").expect("1 OK");
        imap.tls();
        assertTrue(imap.say("2 LOGIN " + bob + "@tegami " + pwB).until("2 ").contains("2 OK"));
        assertTrue(imap.say("3 SELECT INBOX").until("3 ").contains("* 1 EXISTS"));
        String body = imap.say("4 FETCH 1 (BODY[])").until("4 ");
        assertTrue(body.contains("Hello from a mail program.") && body.contains("=?UTF-8?Q?=E3=81=AE?= via SMTP"), body);
        assertEquals("Re: てすとの via SMTP", list(ok(b, "GET", "/messages", qb, null)).get(0).get("subject"));
        assertTrue(body.contains("X-Tegami-Signature: valid; signer=" + alice + "@tegami"), body);
        assertFalse(body.contains("User-Agent"), "the mail program's headers did not travel");
        assertFalse(body.contains("Bcc"), body);
        assertTrue(imap.say("5 UID MOVE 1 Trash").until("5 ").contains("5 OK"));
        assertEquals(List.of(), list(ok(b, "GET", "/messages", qb, null)), "not in the inbox of the page either");
        Object msid = list(ok(b, "GET", "/trash", qb, null)).get(0).get("id");
        // back by the page, and there again as a program without MOVE does it
        ok(b, "POST", "/message/restore", null, body("identity", bob, "id", msid));
        assertTrue(imap.say("5a NOOP").until("5a ").contains("* 1 EXISTS"));
        assertTrue(imap.say("5b COPY 1 Trash").until("5b ").contains("5b OK"));
        assertTrue(imap.say("5c STORE 1 +FLAGS (\\Deleted)").until("5c ").contains("5c OK"));
        assertTrue(imap.say("5d EXPUNGE").until("5d ").contains("* 1 EXPUNGE"));
        assertEquals(1, list(ok(b, "GET", "/trash", qb, null)).size());
        // marked in the inbox only (Shift+Delete), it is in the trash of the page, and the mark lasts
        ok(b, "POST", "/message/restore", null, body("identity", bob, "id", msid));
        imap.say("5e NOOP").until("5e ");
        imap.say("5f STORE 1 +FLAGS (\\Deleted)").until("5f ");
        assertEquals(List.of(), list(ok(b, "GET", "/messages", qb, null)));
        assertEquals(true, map(ok(b, "GET", "/message", qb + "&id=" + msid, null)).get("trashed"));
        assertTrue(imap.say("5g SELECT INBOX").until("5g ").contains("* 1 EXISTS"));
        assertTrue(imap.say("5h FETCH 1 (FLAGS)").until("5h ").contains("\\Deleted"));
        ok(b, "POST", "/message/trash", null, body("identity", bob, "id", msid));
        assertTrue(imap.say("5i NOOP").until("5i ").contains("* 1 EXPUNGE"));
        assertTrue(imap.say("6 SELECT Trash").until("6 ").contains("* 1 EXISTS"));
        imap.say("7 STORE 1 +FLAGS (\\Deleted)").until("7 ");
        assertEquals(List.of(), list(ok(b, "GET", "/trash", qb, null)), "at once: EXPUNGE may come days later");
        assertTrue(imap.say("8 EXPUNGE").until("8 ").contains("* 1 EXPUNGE"));
        assertTrue(list(ok(b, "GET", "/messages", qb, null)).isEmpty(), "emptied from Trash: gone");
        imap.say("9 LOGOUT").until("9 ");

        ok(b, "POST", "/apppasswords/delete", null, body("id",
                list(ok(b, "GET", "/apppasswords", null, null)).get(0).get("id")));
        Line again = new Line(((Number) map(ok(b, "GET", "/mailservers", null, null)).get("imapPort")).intValue());
        again.expect("* OK");
        again.say("1 STARTTLS").expect("1 OK");
        again.tls();
        assertTrue(again.say("2 LOGIN " + bob + "@tegami " + pwB).until("2 ").contains("2 NO"), "withdrawn");
    }

    @Test
    void deliveryIsShownOnceTheRecipientHasDeletedTheMail() throws Exception {
        // M7: confirmation of delivery (off by default), and deletions that wait
        a = engine("a", "");
        String destA = Files.readString(tmp.resolve("a/node/destination.txt"));
        b = engine("b", destA);
        assertTrue(s.runUntil(() -> peers(a) > 0 && peers(b) > 0, 600_000));
        ok(a, "POST", "/setup", null, body("password", "correct horse"));
        ok(b, "POST", "/setup", null, body("password", "battery staple"));
        Map<String, Object> st = map(ok(a, "GET", "/settings", null, null));
        assertEquals("auto", st.get("relays"));
        assertEquals(true, st.get("delayDeletions"));
        assertEquals(false, st.get("confirmDelivery"));
        assertEquals(400, call(a, "POST", "/settings", null, body("relays", "sometimes"), true)[0]);
        ok(a, "POST", "/settings", null, body("confirmDelivery", true));
        Map<String, Object> relays = map(map(call(a, "GET", "/status", null, null, false)[1]).get("relays"));
        assertEquals(false, relays.get("inUse"), "two nodes are too few relays: directly");
        assertEquals(true, relays.get("relaying"));

        String alice = (String) map(ok(a, "POST", "/identities", null, body("name", "Alice"))).get("address");
        String bob = (String) map(ok(b, "POST", "/identities", null, body("name", "Bob"))).get("address");
        assertTrue(s.runUntil(() -> published(a) && published(b), 3_600_000));
        ok(a, "POST", "/send", null, body("identity", alice, "to", bob, "subject", "x", "text", "y", "signed", true));
        assertTrue(s.runUntil(() -> "sent".equals(list(ok(a, "GET", "/sent", null, null)).get(0).get("status")),
                3_600_000));
        ok(b, "POST", "/check", null, body());
        String qb = "identity=" + bob;
        assertTrue(s.runUntil(() -> !list(ok(b, "GET", "/messages", qb, null)).isEmpty(), 3_600_000));
        ok(b, "POST", "/settings", null, body("autoLockMinutes", 0));
        ok(a, "POST", "/settings", null, body("autoLockMinutes", 0));
        assertNull(list(ok(a, "GET", "/sent", null, null)).get(0).get("delivered"),
                "Bob waits up to six hours before deleting");
        // asked every hour without a check by hand; a lost request is made up for by the next
        assertTrue(s.runUntil(() -> list(ok(a, "GET", "/sent", null, null)).get(0).get("delivered") != null,
                24 * 3_600_000L), "delivered once Bob deleted it");
    }

    /** A line-based test client that turns to TLS and trusts any certificate. */
    static final class Line {
        java.net.Socket sock;
        java.io.BufferedReader in;
        java.io.OutputStream out;

        Line(int port) throws Exception {
            sock = new java.net.Socket(java.net.InetAddress.getLoopbackAddress(), port);
            sock.setSoTimeout(30_000);
            streams();
        }

        private void streams() throws Exception {
            in = new java.io.BufferedReader(new java.io.InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
            out = sock.getOutputStream();
        }

        void tls() throws Exception {
            javax.net.ssl.SSLContext ctx = javax.net.ssl.SSLContext.getInstance("TLS");
            ctx.init(null, new javax.net.ssl.TrustManager[] {new javax.net.ssl.X509TrustManager() {
                @Override
                public void checkClientTrusted(java.security.cert.X509Certificate[] c, String t) {
                }

                @Override
                public void checkServerTrusted(java.security.cert.X509Certificate[] c, String t) {
                }

                @Override
                public java.security.cert.X509Certificate[] getAcceptedIssuers() {
                    return new java.security.cert.X509Certificate[0];
                }
            }}, null);
            javax.net.ssl.SSLSocket t = (javax.net.ssl.SSLSocket) ctx.getSocketFactory().createSocket(sock, "localhost",
                    sock.getPort(), true);
            t.startHandshake();
            sock = t;
            streams();
        }

        Line say(String line) throws Exception {
            out.write((line + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            return this;
        }

        void expect(String prefix) throws Exception {
            String l = in.readLine();
            assertTrue(l != null && l.startsWith(prefix), "expected " + prefix + ", got " + l);
        }

        String until(String prefix) throws Exception {
            StringBuilder b = new StringBuilder();
            String l;
            do {
                l = in.readLine();
                b.append(l).append("\n");
            } while (l != null && !l.startsWith(prefix));
            return b.toString();
        }
    }
}
