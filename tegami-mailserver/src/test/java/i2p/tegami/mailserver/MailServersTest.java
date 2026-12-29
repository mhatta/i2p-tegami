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

package i2p.tegami.mailserver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MailServersTest {
    static final String ADDR = "tg1alice@tegami";
    static final String PW = "app-password";
    static final String MSG1 = "From: Bob <tg1bob@tegami>\r\nTo: tg1alice@tegami\r\nSubject: Hello\r\n"
            + "Date: Mon, 21 Dec 2026 10:00:00 +0000\r\n\r\nHi Alice.\r\n";
    static final String MSG2 = "From: tg1carol@tegami\r\nSubject: Files\r\nMIME-Version: 1.0\r\n"
            + "Content-Type: multipart/mixed; boundary=\"b1\"\r\n\r\n"
            + "--b1\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nSee the file.\r\n"
            + "--b1\r\nContent-Type: application/octet-stream; name=\"a.bin\"\r\n"
            + "Content-Transfer-Encoding: base64\r\n\r\nAAEC\r\n--b1--\r\n";

    @TempDir
    Path tmp;
    Fake backend;
    Tls tls;
    SmtpServer smtp;
    ImapServer imap;

    @BeforeEach
    void start() throws Exception {
        backend = new Fake();
        tls = Tls.load(tmp, new SecureRandom());
        smtp = new SmtpServer(0, backend, tls);
        imap = new ImapServer(0, backend, tls);
        smtp.start();
        imap.start();
    }

    @AfterEach
    void stop() throws IOException {
        smtp.close();
        imap.close();
    }

    @Test
    void theCertificateIsMadeOnceAndKept() throws Exception {
        assertTrue(Files.exists(tmp.resolve("tls.crt")));
        assertEquals(tls.fingerprint(), Tls.load(tmp, new SecureRandom()).fingerprint());
        assertEquals(32 * 3 - 1, tls.fingerprint().length());
    }

    @Test
    void smtpSendsOnlyOverTlsAndOnlyToTegami() throws Exception {
        Client s = new Client(smtp.port());
        assertTrue(s.read().startsWith("220"));
        s.send("EHLO me");
        String ehlo = s.until("250 ");
        assertTrue(ehlo.contains("STARTTLS") && !ehlo.contains("AUTH"), ehlo);
        s.send("AUTH PLAIN " + plain(ADDR, PW));
        assertTrue(s.read().startsWith("530"), "no password before TLS");
        s.send("STARTTLS");
        assertTrue(s.read().startsWith("220"));
        s.tls();
        s.send("EHLO me");
        assertTrue(s.until("250 ").contains("AUTH PLAIN LOGIN"));
        s.send("AUTH PLAIN " + plain(ADDR, "wrong"));
        assertTrue(s.read().startsWith("535"));
        s.send("AUTH PLAIN " + plain(ADDR, PW));
        assertTrue(s.read().startsWith("235"));
        s.send("MAIL FROM:<" + ADDR + ">");
        assertTrue(s.read().startsWith("250"));
        s.send("RCPT TO:<someone@example.com>");
        assertTrue(s.read().startsWith("550"), "no relay to the Internet");
        s.send("RCPT TO:<tg1bob@tegami>");
        assertTrue(s.read().startsWith("250"));
        s.send("DATA");
        assertTrue(s.read().startsWith("354"));
        s.send("From: " + ADDR + "\r\nSubject: x\r\n\r\n..a dot line\r\n.");
        assertTrue(s.read().startsWith("250"));
        assertEquals(List.of("tg1bob@tegami"), backend.sentTo);
        assertTrue(new String(backend.sent, StandardCharsets.UTF_8).contains("\r\n.a dot line\r\n"), "dot unstuffed");
        s.send("QUIT");
        assertTrue(s.read().startsWith("221"));
    }

    @Test
    void imapReadsFlagsMovesToTrashAndIdles() throws Exception {
        Client c = new Client(imap.port());
        assertTrue(c.read().contains("LOGINDISABLED"));
        assertTrue(c.cmd("a LOGIN " + ADDR + " " + PW).contains("a NO"), "no password before TLS");
        assertTrue(c.cmd("b STARTTLS").contains("b OK"));
        c.tls();
        assertTrue(c.cmd("c LOGIN " + ADDR + " wrong").contains("c NO"));
        assertTrue(c.cmd("d LOGIN " + ADDR + " {" + PW.length() + "+}\r\n" + PW).contains("d OK"));
        String list = c.cmd("e LIST \"\" \"*\"");
        assertTrue(list.contains("\\Sent) \"/\" \"Sent\"") && list.contains("\\Trash"), list);
        assertTrue(c.cmd("e2 LIST \"\" \"inb%\"").contains("INBOX"));
        assertFalse(c.cmd("e3 LIST \"\" \"(\"").contains("* LIST"), "no pattern of a regular expression");
        String sel = c.cmd("f SELECT INBOX");
        assertTrue(sel.contains("* 2 EXISTS") && sel.contains("UIDVALIDITY 7") && sel.contains("f OK [READ-WRITE]"), sel);
        String f = c.cmd("g UID FETCH 1:* (UID FLAGS RFC822.SIZE ENVELOPE BODY.PEEK[HEADER.FIELDS (SUBJECT)])");
        assertTrue(f.contains("UID 1 ") && f.contains("RFC822.SIZE " + MSG1.length()), f);
        assertTrue(f.contains("\"Hello\"") && f.contains("((\"Bob\" NIL \"tg1bob\" \"tegami\"))"), f);
        assertTrue(f.contains("BODY[HEADER.FIELDS (SUBJECT)] {18}\r\nSubject: Hello\r\n\r\n"), f);
        assertFalse(backend.inbox.get("m1").seen, "PEEK does not set \\Seen");
        String bs = c.cmd("h FETCH 2 (BODYSTRUCTURE BODY[1] BODY[2.MIME])");
        assertTrue(bs.contains("(\"TEXT\" \"PLAIN\" (\"CHARSET\" \"utf-8\") NIL NIL \"7BIT\" 13 1)"), bs);
        assertTrue(bs.contains("\"MIXED\")") && bs.contains("BODY[1] {13}\r\nSee the file."), bs);
        assertTrue(bs.contains("FLAGS (\\Seen)") && backend.inbox.get("m2").seen, bs);
        assertTrue(c.cmd("i UID SEARCH UNSEEN").contains("* SEARCH 1\r\n"));
        assertTrue(c.cmd("j SEARCH SUBJECT files").contains("* SEARCH 2\r\n"));
        String mv = c.cmd("k UID MOVE 1 Trash");
        assertTrue(mv.contains("[COPYUID 9 1 1]") && mv.contains("* 1 EXPUNGE") && mv.contains("k OK"), mv);
        assertTrue(backend.trash.containsKey("m1") && !backend.inbox.containsKey("m1"));
        assertTrue(c.cmd("l STORE 1 +FLAGS (\\Deleted)").contains("FLAGS (\\Seen \\Deleted)"));
        // the mark is still there after the folder was left without EXPUNGE, and can be taken away
        assertTrue(c.cmd("l1 SELECT Trash").contains("* 1 EXISTS"));
        c.cmd("l2 SELECT INBOX");
        assertTrue(c.cmd("l3 FETCH 1 (FLAGS)").contains("\\Deleted"));
        assertTrue(c.cmd("l4 SEARCH DELETED").contains("* SEARCH 1"));
        c.cmd("l5 STORE 1 -FLAGS.SILENT (\\Deleted)");
        assertFalse(backend.inbox.get("m2").deleted);
        backend.inbox.get("m2").deleted = true; // by another connection
        assertTrue(c.cmd("l6 NOOP").contains("* 1 FETCH (FLAGS (\\Seen \\Deleted))"));
        // put back meanwhile, as in the web interface: this connection does not know of it yet
        backend.inbox.get("m2").deleted = false;
        String kept = c.cmd("l6a EXPUNGE");
        assertTrue(!kept.contains("* 1 EXPUNGE") && kept.contains("* 1 FETCH (FLAGS (\\Seen))"), kept);
        assertTrue(backend.inbox.containsKey("m2"));
        c.cmd("l6b STORE 1 +FLAGS (\\Deleted)");
        // marked in the trash, it is gone at once
        c.cmd("l7 SELECT Trash");
        assertTrue(c.cmd("l8 UID STORE 1 +FLAGS (\\Deleted)").contains("l8 OK"));
        assertTrue(backend.trash.isEmpty());
        assertTrue(c.cmd("l9 NOOP").contains("* 1 EXPUNGE"));
        c.cmd("l10 SELECT INBOX");
        assertTrue(c.cmd("m EXPUNGE").contains("* 1 EXPUNGE"));
        assertTrue(backend.inbox.isEmpty());

        backend.inbox.put("m3", new Fake.Msg(MSG1, 3));
        c.send("n IDLE");
        assertTrue(c.read().startsWith("+"));
        String pushed = c.readFor(ImapServer.IDLE_CHECK_MS + 5000, "EXISTS");
        assertTrue(pushed.contains("* 1 EXISTS"), pushed);
        assertTrue(c.cmd("DONE").contains("n OK IDLE"));
        assertTrue(c.cmd("o LOGOUT").contains("* BYE"));
    }

    @Test
    void twoConnectionsInARow() throws Exception {
        for (int k = 0; k < 3; k++) {
            Client c = new Client(imap.port());
            c.read();
            assertTrue(c.cmd("b STARTTLS").contains("b OK"));
            c.tls();
            assertTrue(c.cmd("d LOGIN " + ADDR + " " + PW).contains("d OK"));
            assertTrue(c.cmd("o LOGOUT").contains("* BYE"));
        }
    }

    @Test
    void literalsBeforeTheLoginAreSmallAndSumsDoNotOverflow() throws Exception {
        for (String l : new String[] {"a LOGIN {9000}", "a LOGIN {2147483647}",
            "a LOGIN {1+}\r\nx {2147483647}"}) { // the last two sum to more than an int holds
            Client c = new Client(imap.port());
            c.read();
            c.send(l);
            assertTrue(c.read().startsWith("* BYE"), l);
        }
    }

    @Test
    void commandsSentWithStarttlsAreNotTaken() throws Exception {
        // an attacker on the path could add a command after STARTTLS in the clear
        Client c = new Client(imap.port());
        c.read();
        c.send("a STARTTLS\r\nb LOGIN " + ADDR + " " + PW);
        Thread.sleep(200);
        assertTrue(c.read().startsWith("* BYE"));
    }

    static String plain(String u, String p) {
        return Base64.getEncoder().encodeToString(("\0" + u + "\0" + p).getBytes(StandardCharsets.UTF_8));
    }

    /** A line-based client that can turn to TLS, trusting any certificate. */
    static final class Client {
        Socket s;
        BufferedReader in;
        OutputStream out;

        Client(int port) throws IOException {
            s = new Socket(InetAddress.getLoopbackAddress(), port);
            s.setSoTimeout(30_000);
            wrap();
        }

        private void wrap() throws IOException {
            InputStream i = s.getInputStream();
            in = new BufferedReader(new InputStreamReader(i, StandardCharsets.UTF_8));
            out = s.getOutputStream();
        }

        void tls() throws Exception {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[] {new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] c, String a) {
                }

                @Override
                public void checkServerTrusted(X509Certificate[] c, String a) {
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }}, null);
            SSLSocket t = (SSLSocket) ctx.getSocketFactory().createSocket(s, "localhost", s.getPort(), true);
            t.startHandshake();
            s = t;
            wrap();
        }

        void send(String line) throws IOException {
            out.write((line + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        }

        String read() throws IOException {
            return in.readLine();
        }

        String until(String prefix) throws IOException {
            StringBuilder b = new StringBuilder();
            String l;
            do {
                l = in.readLine();
                b.append(l).append("\r\n");
            } while (l != null && !l.startsWith(prefix));
            return b.toString();
        }

        /** Sends a command and reads up to its tagged answer, literals included. */
        String cmd(String line) throws IOException {
            send(line);
            String tag = line.equals("DONE") ? "n" : line.split(" ")[0];
            return until(tag + " ");
        }

        String readFor(long millis, String want) throws IOException {
            long end = System.currentTimeMillis() + millis;
            StringBuilder b = new StringBuilder();
            while (System.currentTimeMillis() < end) {
                String l = in.readLine();
                b.append(l).append("\r\n");
                if (l == null || l.contains(want)) {
                    break;
                }
            }
            return b.toString();
        }
    }

    /** An account with INBOX, Sent and Trash in memory. */
    static final class Fake implements MailBackend {
        final Map<String, Msg> inbox = new LinkedHashMap<>();
        final Map<String, Msg> trash = new LinkedHashMap<>();
        List<String> sentTo;
        byte[] sent;
        long trashNext = 1;

        static final class Msg {
            final byte[] data;
            final long uid;
            boolean seen;
            boolean deleted;

            Msg(String text, long uid) {
                this.data = text.getBytes(StandardCharsets.UTF_8);
                this.uid = uid;
            }
        }

        Fake() {
            inbox.put("m1", new Msg(MSG1, 1));
            inbox.put("m2", new Msg(MSG2, 2));
        }

        @Override
        public Account login(String user, String password) {
            return user.equals(ADDR) && password.equals(PW) ? account : null;
        }

        @Override
        public void activity() {
        }

        final Account account = new Account() {
            @Override
            public String address() {
                return ADDR;
            }

            @Override
            public List<String> folders() {
                return List.of("INBOX", "Sent", "Trash");
            }

            @Override
            public Folder folder(String name) {
                if (name.equalsIgnoreCase("INBOX")) {
                    return new F("INBOX", inbox, 7);
                }
                if (name.equals("Trash")) {
                    return new F("Trash", trash, 9);
                }
                if (name.equals("Sent")) {
                    return new F("Sent", new LinkedHashMap<>(), 8);
                }
                return null;
            }

            @Override
            public boolean deliverable(String address) {
                return address.endsWith("@tegami");
            }

            @Override
            public void send(List<String> recipients, byte[] message) {
                sentTo = recipients;
                sent = message;
            }
        };

        final class F implements Folder {
            final String name;
            final Map<String, Msg> msgs;
            final long validity;

            F(String name, Map<String, Msg> msgs, long validity) {
                this.name = name;
                this.msgs = msgs;
                this.validity = validity;
            }

            @Override
            public String name() {
                return name;
            }

            @Override
            public long uidValidity() {
                return validity;
            }

            @Override
            public long uidNext() {
                return 100;
            }

            @Override
            public synchronized List<Entry> entries() {
                List<Entry> out = new ArrayList<>();
                for (Map.Entry<String, Msg> e : msgs.entrySet()) {
                    out.add(new Entry(e.getValue().uid, e.getKey(), 1_797_400_000_000L, e.getValue().data.length,
                            e.getValue().seen, e.getValue().deleted));
                }
                return out;
            }

            @Override
            public byte[] content(String id) {
                return msgs.get(id).data;
            }

            @Override
            public void setSeen(String id, boolean seen) {
                msgs.get(id).seen = seen;
            }

            @Override
            public void setDeleted(String id, boolean deleted) {
                if (name.equals("Trash") && deleted) {
                    msgs.remove(id);
                } else {
                    msgs.get(id).deleted = deleted;
                }
            }

            @Override
            public void expunge(String id) {
                msgs.remove(id);
            }

            @Override
            public long copyTo(String id, String folder) {
                if (!folder.equals("Trash")) {
                    return -1;
                }
                Msg m = msgs.get(id);
                Msg t = new Msg(new String(m.data, StandardCharsets.UTF_8), trashNext++);
                trash.put(id, t);
                return t.uid;
            }

            @Override
            public long append(byte[] message) {
                return name.equals("Sent") ? 0 : -1;
            }
        }
    }
}
