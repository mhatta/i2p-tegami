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

import static i2p.tegami.engine.EngineTest.body;
import static i2p.tegami.engine.EngineTest.call;
import static i2p.tegami.engine.EngineTest.list;
import static i2p.tegami.engine.EngineTest.map;
import static i2p.tegami.engine.EngineTest.ok;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.client.ClientConfig;
import i2p.tegami.core.MailConfig;
import i2p.tegami.mailserver.MailBackend;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.transport.VirtualScheduler;
import i2p.tegami.transport.sim.NetworkConditions;
import i2p.tegami.transport.sim.SimNetwork;

/**
 * The data directories of two users of version 0.3.0, written by that
 * version ({@code store-0.3.0.zip}), opened with this one. Alice wrote
 * "first" and "second" to Bob, and he wrote "answer". Each has the other as a
 * contact. Bob has opened "first", moved one mail to the Trash with a mail
 * program, and has an application password.
 */
class UpgradeTest {
    final VirtualScheduler s = new VirtualScheduler(1_797_400_000_000L + 86_400_000L);
    final SimNetwork net = new SimNetwork(s, NetworkConditions.I2P_LIKE, 12);
    @TempDir
    Path tmp;
    Engine a;
    Engine b;

    Engine engine(String name, String builtins) throws Exception {
        Path nodes = tmp.resolve(name + "-builtins.txt");
        Files.writeString(nodes, builtins);
        return new Engine(new ClientConfig(tmp.resolve(name), nodes, 0, null, ClientConfig.AutoLock.STORE,
                EngineTest::cheap, ProtocolParams.DEFAULT, MailConfig.DEFAULT), s, net.addNode());
    }

    @AfterEach
    void close() {
        for (Engine e : new Engine[] {a, b}) {
            if (e != null) {
                e.close();
            }
        }
    }

    private void unpack() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/store-0.3.0.zip");
                ZipInputStream zip = new ZipInputStream(in)) {
            for (ZipEntry e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
                Path p = tmp.resolve(e.getName());
                if (e.isDirectory()) {
                    Files.createDirectories(p);
                } else {
                    Files.createDirectories(p.getParent());
                    Files.write(p, zip.readAllBytes());
                }
            }
        }
    }

    private static Map<String, Object> only(Object l) {
        assertEquals(1, list(l).size(), () -> "" + l);
        return list(l).get(0);
    }

    private static List<Map<String, Object>> messages(Engine e, String address) {
        return list(ok(e, "GET", "/messages", "identity=" + address, null));
    }

    private static long peers(Engine e) {
        return ((Number) map(map(ok(e, "GET", "/status", null, null)).get("node")).get("peers")).longValue();
    }

    @Test
    void fromVersion030() throws Exception {
        unpack();
        List<String> facts = Files.readAllLines(tmp.resolve("facts.txt"));
        String oldAlice = facts.get(0);
        String oldBob = facts.get(1);
        String oldPassword = facts.get(2);

        a = engine("a", "");
        b = engine("b", Files.readString(tmp.resolve("a/node/destination.txt")));
        // the old password opens the store, and with it converts it, but is for an address that is gone
        MailGateway gateway = new MailGateway(b);
        assertEquals(null, gateway.login(oldBob + "@tegami", oldPassword));
        assertEquals(false, map(map(ok(b, "GET", "/status", null, null)).get("mail")).get("unlocked"),
                "a password that opens nothing leaves the store locked");
        ok(b, "POST", "/unlock", null, body("password", "battery staple"));
        assertEquals(List.of(), list(ok(b, "GET", "/apppasswords", null, null)));
        assertFalse(Files.readString(tmp.resolve("b/mail/apppasswords")).contains("box"));

        ok(a, "POST", "/unlock", null, body("password", "correct horse"));
        Map<String, Object> aliceNow = only(ok(a, "GET", "/identities", null, null));
        String alice = (String) aliceNow.get("address");
        String bob = (String) only(ok(b, "GET", "/identities", null, null)).get("address");
        assertNotEquals(oldAlice, alice);
        assertEquals("Alice", aliceNow.get("name"));
        assertEquals(oldAlice, aliceNow.get("oldAddress"));

        // the user is told, until they say that they know
        assertEquals(Map.of("name", "Alice", "old", oldAlice, "address", alice),
                only(ok(a, "GET", "/identities/new", null, null)));
        ok(a, "POST", "/identities/new/seen", null, body());
        assertEquals(List.of(), list(ok(a, "GET", "/identities/new", null, null)));

        // mail, what was read, sent mail and the Trash are as they were
        assertEquals(1, messages(b, bob).size());
        List<Map<String, Object>> received = new java.util.ArrayList<>(messages(b, bob));
        received.add(only(ok(b, "GET", "/trash", "identity=" + bob, null)));
        for (Map<String, Object> m : received) {
            assertEquals("first".equals(m.get("subject")), m.get("seen"), () -> "" + m);
            assertEquals(oldAlice, m.get("signer"));
            Map<String, Object> full = map(ok(b, "GET", "/message", "identity=" + bob + "&id=" + m.get("id"), null));
            assertEquals("text of " + m.get("subject"), full.get("text"));
            assertEquals(true, full.get("oldSigner"));
            assertEquals(List.of(oldBob), full.get("toAddresses"));
        }
        assertEquals("answer", only(messages(a, alice)).get("subject"));
        assertEquals(2, list(ok(a, "GET", "/sent", null, null)).size());
        for (Map<String, Object> m : list(ok(a, "GET", "/sent", null, null))) {
            assertEquals(alice, m.get("from"));
            assertEquals(oldBob, m.get("to"));
        }
        String password = (String) map(ok(b, "POST", "/apppasswords", null, body("identity", bob))).get("password");
        MailBackend.Account account = gateway.login(bob + "@tegami", password);
        assertEquals(1, account.folder("INBOX").entries().size());
        assertEquals(1, account.folder("Trash").entries().size());
        assertEquals(1, account.folder("Sent").entries().size());

        // the old contact is marked, and nothing goes to it
        Map<String, Object> contact = only(ok(a, "GET", "/contacts", null, null));
        assertEquals(oldBob, contact.get("address"));
        assertEquals(true, contact.get("old"));
        for (String field : List.of("to", "bcc")) {
            Object[] refused = call(a, "POST", "/send", null, body("identity", alice, "to", bob, field, oldBob,
                    "subject", "x", "text", "x", "signed", true), true);
            assertEquals(400, refused[0]);
            assertTrue(refused[1].toString().contains("0.3.0"), refused[1].toString());
        }
        assertThrows(MailBackend.MailException.class, () -> account.send(List.of(oldAlice + "@tegami"),
                ("From: <" + bob + "@tegami>\r\nTo: <" + oldAlice + "@tegami>\r\n\r\nx").getBytes(StandardCharsets.UTF_8)));

        // and mail goes between the new addresses
        assertTrue(s.runUntil(() -> peers(a) > 0 && peers(b) > 0, 600_000));
        assertTrue(s.runUntil(() -> List.of(a, b).stream().allMatch(e ->
                ((Number) only(ok(e, "GET", "/identities", null, null)).get("published")).longValue() > 0), 7_200_000));
        ok(a, "POST", "/send", null, body("identity", alice, "to", bob, "subject", "new", "text", "x", "signed", true));
        assertTrue(s.runUntil(() -> list(ok(a, "GET", "/sent", null, null)).stream()
                .allMatch(m -> "sent".equals(m.get("status"))), 3_600_000), () -> "" + ok(a, "GET", "/sent", null, null));
        ok(b, "POST", "/check", null, body());
        assertTrue(s.runUntil(() -> messages(b, bob).size() == 2, 3_600_000));
        Map<String, Object> got = messages(b, bob).get(0);
        assertEquals("new", got.get("subject"));
        assertEquals(alice, got.get("signer"));

        // the new address stays when the store is opened again
        a.close();
        a = engine("a", "");
        ok(a, "POST", "/unlock", null, body("password", "correct horse"));
        assertEquals(alice, only(ok(a, "GET", "/identities", null, null)).get("address"));
        assertEquals(1, messages(a, alice).size());
    }
}
