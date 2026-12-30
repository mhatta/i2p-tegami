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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.client.ClientConfig;
import i2p.tegami.client.MessageSummary;
import i2p.tegami.client.Mime;
import i2p.tegami.client.TegamiClient;
import i2p.tegami.crypto.store.KdfParameters;
import i2p.tegami.transport.VirtualScheduler;
import i2p.tegami.transport.sim.NetworkConditions;
import i2p.tegami.transport.sim.SimNetwork;

class EchoTest {
    private static final SecureRandom R = new SecureRandom();
    private static final long HOUR = 3_600_000;
    private final VirtualScheduler s = new VirtualScheduler(1_797_400_000_000L);
    private final SimNetwork net = new SimNetwork(s, NetworkConditions.PERFECT, 5);
    private final AtomicLong free = new AtomicLong(Long.MAX_VALUE);
    /** Thrown the next time it looks for new mail. */
    private Error error;
    private final List<AutoCloseable> open = new ArrayList<>();
    @TempDir
    Path tmp;
    private EchoConfig config;
    private TegamiClient echoClient;
    private Echo echo;
    private TegamiClient alice;
    private String aliceAddress;

    static EchoConfig config(String text, Path base) throws IOException {
        Properties p = new Properties();
        p.load(new StringReader(text));
        return EchoConfig.parse(p, base);
    }

    private TegamiClient client(String name) throws Exception {
        TegamiClient c = new TegamiClient(new ClientConfig(tmp.resolve(name), tmp.resolve("nodes.txt"), 0, null,
                ClientConfig.AutoLock.SCREEN), s);
        c.startNode(net.addNode());
        open.add(c);
        return c;
    }

    private void startEcho() throws Exception {
        echoClient = client("echo");
        echo = new Echo(config, echoClient, s, R, () -> {
            Error e = error;
            error = null;
            if (e != null) {
                throw e;
            }
            return free.get();
        });
        echo.open(R);
    }

    @BeforeEach
    void start() throws Exception {
        config = config("operator = Somebody\ndata.dir = echo\nkey.file = echo.key\nlimit.address = 2\n", tmp);
        TegamiClient hub = client("hub");
        Files.copy(tmp.resolve("hub/node/destination.txt"), tmp.resolve("nodes.txt"));
        client("other");
        assertNotNull(hub);
        startEcho();
        alice = client("alice");
        byte[] key = new byte[32];
        R.nextBytes(key);
        alice.setupWithKey(key);
        alice.setAutoLockMinutes(0);
        aliceAddress = alice.createIdentity("Alice").address().toString();
        assertTrue(s.runUntil(() -> alice.identity(aliceAddress).published() > 0
                && echoClient.identity(echo.address()).published() > 0, HOUR));
    }

    @AfterEach
    void close() throws Exception {
        for (AutoCloseable c : open) {
            c.close();
        }
    }

    private void send(String subject, String text, List<Mime.Attachment> attachments, boolean signed) throws Exception {
        alice.send(signed ? aliceAddress : null, echo.address(), subject, text, attachments, signed);
        assertTrue(s.runUntil(() -> !alice.sending(), HOUR));
    }

    private List<MessageSummary> inbox(int want) throws Exception {
        for (int i = 0; i < 12 && alice.messages(aliceAddress).size() < want; i++) {
            s.advance(300_000);
            var check = alice.check();
            assertTrue(s.runUntil(check::isDone, HOUR));
        }
        return alice.messages(aliceAddress);
    }

    @Test
    void answersOnceAndKeepsNothing() throws Exception {
        send("試し", "こんにちは", List.of(new Mime.Attachment("a\u202eb.txt", null, "abc".getBytes(StandardCharsets.UTF_8))), true);
        List<MessageSummary> got = inbox(1);
        assertEquals(1, got.size());
        assertEquals(echo.address(), got.get(0).signer());
        Mime.Parsed p = Mime.parse(alice.message(aliceAddress, got.get(0).id()).message());
        assertEquals("Re: 試し", p.subject());
        assertTrue(Reply.isOne(p));
        assertTrue(p.text().contains("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"), p.text());
        assertTrue(p.text().contains("a_b.txt, 3 bytes"), p.text());
        assertTrue(p.text().contains("run by Somebody."), p.text());
        assertTrue(p.text().contains("UTC (as your mail says)"), p.text());
        assertFalse(p.text().contains("こんにちは"), "nothing of what the mail said");

        s.advance(HOUR);
        assertTrue(echoClient.allMessages(echo.address()).isEmpty());
        assertTrue(echoClient.sent().isEmpty());
        assertEquals(List.of(), echoClient.document("echo"));
        assertEquals(Map.of("answered", 1), echo.counts());
        s.advance(3 * HOUR);
        assertEquals(1, inbox(2).size(), "once");
    }

    @Test
    void whatIsNotAnswered() throws Exception {
        send("anonymous", "x", List.of(), false);
        send("Re: test", Reply.FIRST_LINE + "\n\n...", List.of(), true);
        for (int i = 0; i < 3; i++) {
            send("mail " + i, "x", List.of(), true);
        }
        assertEquals(2, inbox(3).size(), "two for each address in a day, as configured");
        assertTrue(echoClient.allMessages(echo.address()).isEmpty());
        assertEquals(Map.of("answered", 2, "from an echo", 1, "above the limit", 1), echo.counts(), "anonymous mail is not even taken");
        s.advance(24 * HOUR);
        send("tomorrow", "x", List.of(), true);
        assertEquals(3, inbox(3).size());
    }

    @Test
    void goesOnAfterARestart() throws Exception {
        send("before", "x", List.of(), true);
        assertTrue(s.runUntil(() -> {
            try {
                return !echoClient.sent().isEmpty();
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        }, HOUR), "on its way");
        String address = echo.address();
        echo.close();
        open.remove(echoClient);
        startEcho();
        assertEquals(address, echo.address());
        List<MessageSummary> got = inbox(1);
        assertEquals(1, got.size());
        s.advance(2 * HOUR);
        assertEquals(1, inbox(2).size(), "not twice");
        assertTrue(echoClient.sent().isEmpty());
        assertTrue(echoClient.allMessages(address).isEmpty());
    }

    /** Everybody who ever tried would cost a mailbox to read for half a year, and 7 KB of the state. */
    @Test
    void keepsNothingOfThoseItAnswered() throws Exception {
        Path state = tmp.resolve("echo/mail/state");
        long before = Files.size(state);
        send("one", "x", List.of(), true);
        assertEquals(1, inbox(1).size());
        s.advance(HOUR);
        send("two", "x", List.of(), true);
        assertEquals(2, inbox(2).size());
        assertEquals(Boolean.FALSE, alice.sent().get(0).recipients().get(0).privateMailbox());
        s.advance(HOUR);
        assertTrue(Files.size(state) < before + 500, before + " to " + Files.size(state));
    }

    /** Nobody would start the timer again, and the program would run on without answering. */
    @Test
    void goesOnAfterAnError() throws Exception {
        error = new OutOfMemoryError("a test");
        s.advance(300_000);
        assertNull(error, "it was thrown");
        send("after", "x", List.of(), true);
        assertEquals(1, inbox(1).size());
    }

    @Test
    void aFullDiskStopsFetching() throws Exception {
        free.set(1);
        s.advance(300_000);
        send("x", "x", List.of(), true);
        s.advance(HOUR);
        assertTrue(echo.counts().isEmpty());
        free.set(Long.MAX_VALUE);
        assertEquals(1, inbox(1).size());
    }

    @Test
    void theKeyFileIsNeeded() throws Exception {
        echo.close();
        open.remove(echoClient);
        Path key = tmp.resolve("echo.key");
        assertEquals(32, Files.size(key));
        Files.write(key, new byte[32]);
        assertThrows(Exception.class, this::startEcho);
        Files.write(key, new byte[31]);
        assertThrows(IOException.class, this::startEcho);
        Files.delete(key);
        assertThrows(IOException.class, this::startEcho, "a new key would not open the old store");
        assertFalse(Files.exists(key));
    }

    @Test
    void limitsCountADayAndAnHour() {
        Limits l = new Limits(2, 3, R);
        assertTrue(l.take("a", 0));
        assertTrue(l.take("a", 1));
        assertFalse(l.take("a", 2));
        assertTrue(l.take("b", 3));
        assertFalse(l.take("c", 4), "three in an hour");
        assertTrue(l.take("c", HOUR));
        assertFalse(l.take("a", HOUR + 1));
        assertTrue(l.take("a", 24 * HOUR));
    }

    @Test
    void configurationFile() throws Exception {
        EchoConfig c = config("operator = X\ni2cp.option.inbound.length = 2\n", tmp);
        assertEquals("Tegami Echo", c.name());
        assertEquals("2", c.i2cp().options().get("inbound.length"));
        assertEquals(tmp.resolve("data").resolve("store.key"), c.keyFile());
        assertEquals(1024L << 20, c.minFree());
        for (String bad : List.of("", "operator = X\npoll.minutes = 0", "operator = X\nlimit.all = many", "operator = X\ni2cp = nonsense")) {
            assertThrows(IOException.class, () -> config(bad, tmp), bad);
        }
    }
}
