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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.List;

import org.junit.jupiter.api.Test;

class MimeTest {
    static final SecureRandom R = new SecureRandom();
    static final String A = "tg1aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa@tegami";
    static final String B = "tg1bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb@tegami";

    static String s(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }

    @Test
    void plainAsciiMail() {
        byte[] raw = Mime.compose("Alice", A, B, "Hello", "Hi Bob,\nsee you.\n", List.of(), 1_797_400_000_000L, R);
        String t = s(raw);
        assertTrue(t.contains("From: \"Alice\" <" + A + ">\r\n"), t);
        assertTrue(t.contains("To: <" + B + ">\r\n"));
        assertTrue(t.contains("Content-Transfer-Encoding: 7bit"));
        assertTrue(t.contains("Hi Bob,\r\nsee you.\r\n"));
        Mime.Parsed p = Mime.parse(raw);
        assertEquals("\"Alice\" <" + A + ">", p.from());
        assertEquals("Hello", p.subject());
        assertEquals("Hi Bob,\nsee you.\n", p.text());
        assertTrue(p.attachments().isEmpty());
    }

    @Test
    void japaneseNameSubjectBodyAndAttachments() {
        byte[] pdf = new byte[5000];
        R.nextBytes(pdf);
        String longSubject = "手紙のテスト、とても長い件名で折り返しが必要になるかどうかを確かめる";
        byte[] raw = Mime.compose("八田真行", A, B, longSubject, "こんにちは\n二行目", List.of(
                new Mime.Attachment("報告書.pdf", "application/pdf", pdf),
                new Mime.Attachment("notes.txt", "text/plain", "plain".getBytes(StandardCharsets.UTF_8)),
                new Mime.Attachment("x\"y\r\n.bin", "bad type!", new byte[] {1, 2})), 0, R);
        String t = new String(raw, StandardCharsets.US_ASCII);
        for (char c : t.toCharArray()) {
            assertTrue(c < 0x80, "the message is 7-bit");
        }
        Mime.Parsed p = Mime.parse(raw);
        assertEquals(longSubject, p.subject());
        assertEquals("八田真行 <" + A + ">", p.from());
        assertEquals("こんにちは\n二行目", p.text());
        assertEquals(3, p.attachments().size());
        assertEquals("報告書.pdf", p.attachments().get(0).name());
        assertEquals("application/pdf", p.attachments().get(0).type());
        assertEquals(5000, p.attachments().get(0).size());
        assertEquals("notes.txt", p.attachments().get(1).name());
        assertEquals("application/octet-stream", p.attachments().get(2).type());
        assertEquals("x_y__.bin", p.attachments().get(2).name());
        assertArrayEquals(pdf, Mime.attachment(raw, 0));
        assertEquals("plain", s(Mime.attachment(raw, 1)));
        assertNull(Mime.attachment(raw, 3));
    }

    @Test
    void anonymousMailHasNoFrom() {
        byte[] raw = Mime.compose(null, null, B, "", "x", List.of(), 0, R);
        assertTrue(!s(raw).contains("From:"));
        assertNull(Mime.parse(raw).from());
    }

    @Test
    void headerInjectionIsDefused() {
        byte[] raw = Mime.compose("Eve\r\nBcc: x", A, B, "s\r\nX-Evil: 1", "", List.of(), 0, R);
        String t = s(raw);
        assertTrue(!t.contains("\r\nBcc:") && !t.contains("\r\nX-Evil:"), t);
    }

    @Test
    void readsMailFromOtherPrograms() {
        String m = "From: =?ISO-8859-1?Q?Andr=E9?= <a@b>\r\n"
                + "Subject: =?UTF-8?B?5omL57SZ?= =?UTF-8?B?44Gu?=\r\n"
                + " =?UTF-8?Q?=E3=83=86=E3=82=B9=E3=83=88?=\r\n"
                + "Content-Type: multipart/mixed; boundary=\"outer\"\r\n\r\n"
                + "preamble\r\n--outer\r\n"
                + "Content-Type: multipart/alternative; boundary=inner\r\n\r\n"
                + "--inner\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n"
                + "caf=C3=A9 soft=\r\nbreak\r\n"
                + "--inner\r\nContent-Type: text/html\r\n\r\n<p>caf&eacute;</p>\r\n--inner--\r\n"
                + "--outer\r\nContent-Type: application/octet-stream\r\n"
                + "Content-Disposition: attachment; filename*0*=UTF-8''%E6%97%A5; filename*1*=%E6%9C%AC.txt\r\n"
                + "Content-Transfer-Encoding: base64\r\n\r\naGk=\r\n--outer--\r\nepilogue\r\n";
        Mime.Parsed p = Mime.parse(m.getBytes(StandardCharsets.ISO_8859_1));
        assertEquals("Andr\u00e9 <a@b>", p.from());
        assertEquals("手紙のテスト", p.subject());
        assertEquals("caf\u00e9 softbreak", p.text());
        assertEquals(1, p.attachments().size());
        assertEquals("日本.txt", p.attachments().get(0).name());
        assertEquals("hi", s(Mime.attachment(m.getBytes(StandardCharsets.ISO_8859_1), 0)));
    }

    @Test
    @org.junit.jupiter.api.Timeout(30)
    void craftedMailIsReadInReasonableTime() {
        // each of these took hours with a cost that grew with the square of the length
        for (String open : new String[] {"<", "<script>", "<style ", "<br"}) {
            byte[] m = ("Content-Type: text/html\r\n\r\n" + open.repeat(4_000_000 / open.length()))
                    .getBytes(StandardCharsets.ISO_8859_1);
            Mime.parse(m);
        }
        byte[] folds = ("Subject: a\r\n" + " b\r\n".repeat(4_000_000) + "\r\nbody").getBytes(StandardCharsets.ISO_8859_1);
        assertTrue(Mime.parse(folds).subject().startsWith("a b b"));
    }

    @Test
    void htmlTagsGoAndTextStays() {
        assertEquals("a\nb\nc\n\nd 1 < 2", Mime.stripHtml("<P CLASS=x>a<BR/>b<br />c</P><STYLE>p{}</STYLE ><b>d</b> 1 < 2"));
        assertEquals("x", Mime.stripHtml("x<script>never closed"));
    }

    @Test
    void htmlOnlyMailIsShownAsText() {
        String m = "Content-Type: text/html; charset=utf-8\r\n\r\n"
                + "<html><script>alert(1)</script><p>Hello<br>World &amp; you</p></html>";
        assertEquals("Hello\nWorld & you", Mime.parse(m.getBytes(StandardCharsets.UTF_8)).text());
    }

    /** One mail of 18 MB, nested eight times, took the memory of a node or a phone. */
    @Test
    void nestingCostsNoMemory() {
        StringBuilder h = new StringBuilder("Content-Type: multipart/mixed; boundary=b0\r\n\r\n");
        for (int i = 0; i < Mime.MAX_DEPTH; i++) {
            h.append("--b").append(i).append("\r\nContent-Type: ").append(i < Mime.MAX_DEPTH - 1
                    ? "multipart/mixed; boundary=b" + (i + 1) : "application/x; name=q").append("\r\n\r\n");
        }
        byte[] raw = (h + "x".repeat(4_000_000)).getBytes(StandardCharsets.US_ASCII);
        var threads = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long before = threads.getCurrentThreadAllocatedBytes();
        Mime.Parsed p = Mime.parse(raw);
        long took = threads.getCurrentThreadAllocatedBytes() - before;
        assertEquals(4_000_000, p.attachments().get(0).size());
        assertTrue(took < 2L * raw.length, took + " bytes");
    }

    @Test
    void nestingIsBounded() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 50; i++) {
            b.append("Content-Type: multipart/mixed; boundary=b").append(i).append("\r\n\r\n--b").append(i)
                    .append("\r\n");
        }
        b.append("Content-Type: text/plain\r\n\r\ndeep");
        Mime.Parsed p = Mime.parse(b.toString().getBytes(StandardCharsets.US_ASCII));
        assertTrue(p.text().length() < 10_000);
    }

    @Test
    void garbageDoesNotThrow() {
        for (int i = 0; i < 2000; i++) {
            byte[] junk = new byte[R.nextInt(400)];
            R.nextBytes(junk);
            Mime.parse(junk);
            Mime.attachment(junk, 0);
        }
    }
}
