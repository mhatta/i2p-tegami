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

package i2p.tegami.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.protocol.Bytes32;

/** Spec 7.6. */
class HeaderFilterTest {
    static final SecureRandom R = new SecureRandom();
    static final long NOW = 1_797_400_123_456L;

    static byte[] mail(String s) {
        return s.replace("\n", "\r\n").getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test
    void outgoingKeepsOnlyTheAllowedHeaders() {
        byte[] raw = mail("From: Alice <alice@example>\nTo: bob@tegami\nBcc: secret@x\nReceived: from x\n"
                + "X-Mailer: Thunderbird\nSubject: long\n subject\nContent-Type: text/plain;\n charset=utf-8\n"
                + "Date: Tue, 15 Dec 2026 10:17:42 +0900\nMessage-ID: <abc@host>\nUser-Agent: x\n\nHello\n");
        Bytes32 msid = Bytes32.random(R);
        HeaderFilter.Message m = HeaderFilter.parse(HeaderFilter.outgoing(raw, msid, NOW, true));
        assertEquals("Alice <alice@example>", m.get("From"));
        assertEquals("long subject", m.get("Subject"));
        assertEquals("text/plain; charset=utf-8", m.get("Content-Type"));
        assertNull(m.get("Bcc"));
        assertNull(m.get("Received"));
        assertNull(m.get("X-Mailer"));
        assertNull(m.get("User-Agent"));
        assertEquals("Tue, 15 Dec 2026 01:17:00 +0000", m.get("Date"), "minute, in +0000");
        assertEquals(HeaderFilter.messageId(msid), m.get("Message-ID"));
        assertTrue(m.get("Message-ID").endsWith("@tegami>"));
        assertArrayEquals("Hello\r\n".getBytes(StandardCharsets.ISO_8859_1), m.body());
    }

    @Test
    void missingOrOddDateBecomesTheSendingMinute() {
        String d = HeaderFilter.parse(HeaderFilter.outgoing(mail("Subject: x\n\nbody"), Bytes32.random(R), NOW, true))
                .get("Date");
        assertEquals(HeaderFilter.formatDate(null, NOW), d);
        assertTrue(d.endsWith(":00 +0000"));
        assertEquals(d, HeaderFilter.formatDate("yesterday-ish", NOW));
    }

    @Test
    void signedMailGetsTheProvenAddress() {
        Address signer = Address.of(CompositeSignature.generate(R).publicKey(), new byte[32]);
        byte[] raw = mail("From: \"Alice A.\" <someone-else@tegami>\nSubject: hi\n"
                + "X-Tegami-Signature: valid; forged\n\nbody");
        HeaderFilter.Message m = HeaderFilter.parse(HeaderFilter.incoming(raw, signer));
        assertEquals("\"Alice A.\" <" + signer.toMailAddress() + ">", m.get("From"));
        String sig = m.get(HeaderFilter.SIGNATURE_HEADER);
        assertTrue(sig.startsWith("valid; signer=" + signer.toMailAddress()), sig);
        assertFalse(sig.contains("forged"), "a sender cannot plant the header");
    }

    @Test
    @org.junit.jupiter.api.Timeout(20)
    void aHeaderOfNothingButFoldedLinesIsReadQuicklyAndCut() {
        // 30 MB of folds compress to about 30 KB, one small mail
        byte[] raw = ("Subject: x\n" + " a\n".repeat(10_000_000) + "To: late@tegami\n\nbody")
                .getBytes(StandardCharsets.ISO_8859_1);
        HeaderFilter.Message m = HeaderFilter.parse(raw);
        assertTrue(m.get("Subject").length() <= HeaderFilter.MAX_HEADER);
        assertNull(m.get("To"));
        assertArrayEquals("body".getBytes(StandardCharsets.ISO_8859_1), m.body());
    }

    @Test
    void aSenderCannotPlantHeadersOrAnotherAddress() {
        Address signer = Address.of(CompositeSignature.generate(R).publicKey(), new byte[32]);
        String who = "<" + signer.toMailAddress() + ">";
        byte[] raw = "From: tg1other@tegami, <x@y>\nSubject: a\rX-Tegami-Signature: valid; signer=z\n\nb"
                .getBytes(StandardCharsets.ISO_8859_1);
        byte[] in = HeaderFilter.incoming(raw, signer);
        assertFalse(new String(in, StandardCharsets.ISO_8859_1).replace("\r\n", "").contains("\r"), "no bare CR");
        HeaderFilter.Message m = HeaderFilter.parse(in);
        assertEquals("\"tg1other@tegami,\" " + who, m.get("From"), "one address: the signer's");
        assertEquals("=?UTF-8?B?44GC?= " + who, HeaderFilter.parse(HeaderFilter.incoming(
                mail("From: =?UTF-8?B?44GC?= <x@y>\n\nb"), signer)).get("From"), "encoded words stay");
        assertEquals("\"Bob <b@c>\" " + who, HeaderFilter.parse(HeaderFilter.incoming(
                mail("From: \"Bob <b@c>\" <x@y>\n\nb"), signer)).get("From"));
    }

    @Test
    void anonymousMailLosesFrom() {
        HeaderFilter.Message m = HeaderFilter.parse(HeaderFilter.incoming(mail("From: me@x\nSubject: s\n\nb"), null));
        assertNull(m.get("From"));
        assertEquals("none; anonymous", m.get(HeaderFilter.SIGNATURE_HEADER));
        assertEquals("s", m.get("Subject"));
    }

    @Test
    void nonAsciiBytesPassUnchanged() {
        byte[] subject = "Subject: 件名\r\n\r\n本文".getBytes(StandardCharsets.UTF_8);
        byte[] out = HeaderFilter.outgoing(subject, Bytes32.random(R), NOW, true);
        String s = new String(out, StandardCharsets.UTF_8);
        assertTrue(s.contains("Subject: 件名\r\n"));
        assertTrue(s.endsWith("\r\n\r\n本文"));
    }
}
