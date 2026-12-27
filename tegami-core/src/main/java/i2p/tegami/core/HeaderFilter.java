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

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.Base32;
import i2p.tegami.crypto.Bytes;
import i2p.tegami.protocol.Bytes32;

/**
 * The mail headers that may travel (spec 7.6).
 *
 * <p>Outgoing: only {@code From}, {@code To}, {@code Cc}, {@code Subject},
 * {@code Date}, {@code Message-ID}, {@code In-Reply-To}, {@code References},
 * {@code MIME-Version} and {@code Content-*} are kept; {@code Bcc} always
 * goes. {@code Date} is cut to the minute and given in {@code +0000};
 * {@code Message-ID} becomes {@code <Base32(MSID)@tegami>}. An unsigned
 * mail is anonymous, so {@code From} goes too, and so do
 * {@code In-Reply-To} and {@code References}: they name mail that only the
 * sender has.
 *
 * <p>Incoming: the same list is applied again, so a sender cannot plant
 * other headers. For a signed mail the address in {@code From} is replaced
 * by the address the signature proves; the display name stays but is not
 * verified, which {@code X-Tegami-Signature} tells the mail program. For an
 * unsigned mail {@code From} is removed.
 *
 * <p>Header lines are handled as bytes (ISO-8859-1 round-trips them), so
 * non-ASCII headers pass unchanged; folded lines are unfolded.
 */
public final class HeaderFilter {
    static final Set<String> ALLOWED = Set.of("from", "to", "cc", "subject", "date", "message-id", "in-reply-to",
            "references", "mime-version");
    /** Added on receipt only; never sent. */
    public static final String SIGNATURE_HEADER = "X-Tegami-Signature";
    private static final DateTimeFormatter OUT = DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss '+0000'",
            Locale.ENGLISH);

    /**
     * Longest header block read; what comes after it is dropped. Header
     * lines are handled one by one, and a message of nothing but header
     * lines, which compresses to almost nothing, must not fill the memory.
     */
    static final int MAX_HEADER = 256 * 1024;

    private HeaderFilter() {
    }

    /** A parsed message: unfolded header fields and the body bytes. */
    record Message(List<String[]> fields, byte[] body) {
        String get(String name) {
            for (String[] f : fields) {
                if (f[0].equalsIgnoreCase(name)) {
                    return f[1];
                }
            }
            return null;
        }

        byte[] encode() {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (String[] f : fields) {
                Bytes.append(out, (f[0] + ": " + f[1] + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
            }
            Bytes.append(out, "\r\n".getBytes(StandardCharsets.ISO_8859_1));
            Bytes.append(out, body);
            return out.toByteArray();
        }
    }

    static Message parse(byte[] raw) {
        int split = -1;
        int sepLen = 0;
        for (int i = 0; i + 1 < raw.length; i++) {
            if (raw[i] == '\n' && raw[i + 1] == '\n') {
                split = i;
                sepLen = 2;
                break;
            }
            if (i + 3 < raw.length && raw[i] == '\r' && raw[i + 1] == '\n' && raw[i + 2] == '\r'
                    && raw[i + 3] == '\n') {
                split = i;
                sepLen = 4;
                break;
            }
        }
        int headLen = split < 0 ? raw.length : split;
        if (headLen > MAX_HEADER) {
            headLen = MAX_HEADER;
            while (headLen > 0 && raw[headLen - 1] != '\n') {
                headLen--; // whole lines only
            }
        }
        String head = new String(raw, 0, headLen, StandardCharsets.ISO_8859_1);
        byte[] body = split < 0 ? new byte[0]
                : java.util.Arrays.copyOfRange(raw, split + sepLen, raw.length);
        List<String[]> fields = new ArrayList<>();
        String name = null;
        StringBuilder value = new StringBuilder();
        for (String line : head.split("\r?\n", -1)) {
            if (line.isEmpty()) {
                continue;
            }
            if ((line.charAt(0) == ' ' || line.charAt(0) == '\t') && name != null) {
                value.append(line);
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue; // not a header field; dropped
            }
            if (name != null) {
                fields.add(new String[] {name, clean(value)});
            }
            name = clean(line.substring(0, colon)).trim();
            value.setLength(0);
            value.append(line.substring(colon + 1).trim());
        }
        if (name != null) {
            fields.add(new String[] {name, clean(value)});
        }
        return new Message(fields, body);
    }

    /** The first header of that name in a message, unfolded, or {@code null}. */
    public static String header(byte[] raw, String name) {
        return parse(raw).get(name);
    }

    /** Without control characters: some mail programs take a bare CR for a line end, and would see another header. */
    private static String clean(CharSequence s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.append(c < 0x20 && c != '\t' || c == 0x7F ? ' ' : c);
        }
        return b.toString();
    }

    private static boolean allowed(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return ALLOWED.contains(n) || n.startsWith("content-");
    }

    private static List<String[]> keepAllowed(List<String[]> fields) {
        List<String[]> out = new ArrayList<>();
        for (String[] f : fields) {
            if (allowed(f[0])) {
                out.add(f);
            }
        }
        return out;
    }

    /** What an unsigned mail leaves out: it would tell who sent it. */
    private static final Set<String> TELLS_SENDER = Set.of("from", "in-reply-to", "references");

    /**
     * Prepares a message for sending (spec 7.6).
     *
     * @param signed whether the mail is signed; one that is not says nothing of its sender
     */
    public static byte[] outgoing(byte[] raw, Bytes32 msid, long nowMillis, boolean signed) {
        Message m = parse(raw);
        List<String[]> fields = new ArrayList<>();
        String date = null;
        for (String[] f : keepAllowed(m.fields())) {
            if (f[0].equalsIgnoreCase("date")) {
                date = f[1];
            } else if (!f[0].equalsIgnoreCase("message-id")
                    && (signed || !TELLS_SENDER.contains(f[0].toLowerCase(Locale.ROOT)))) {
                fields.add(f);
            }
        }
        fields.add(new String[] {"Date", formatDate(date, nowMillis)});
        fields.add(new String[] {"Message-ID", messageId(msid)});
        return new Message(fields, m.body()).encode();
    }

    /** {@code <Base32(MSID)@tegami>} (spec 7.6). */
    public static String messageId(Bytes32 msid) {
        return "<" + Base32.encode(msid.bytes()) + "@" + Address.MAIL_DOMAIN + ">";
    }

    static String formatDate(String date, long nowMillis) {
        ZonedDateTime t;
        try {
            t = date == null ? null : ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME);
        } catch (DateTimeParseException e) {
            t = null;
        }
        Instant i = t == null ? Instant.ofEpochMilli(nowMillis) : t.toInstant();
        return OUT.format(i.truncatedTo(ChronoUnit.MINUTES).atZone(ZoneOffset.UTC));
    }

    /**
     * Prepares a received message for the mailbox (spec 7.6).
     *
     * @param signer the address proved by the signature, or {@code null} for anonymous mail
     */
    public static byte[] incoming(byte[] raw, Address signer) {
        Message m = parse(raw);
        List<String[]> fields = new ArrayList<>();
        String from = null;
        for (String[] f : keepAllowed(m.fields())) {
            if (f[0].equalsIgnoreCase("from")) {
                from = f[1];
            } else {
                fields.add(f);
            }
        }
        if (signer != null) {
            String name = displayName(from);
            String addr = "<" + signer.toMailAddress() + ">";
            fields.add(0, new String[] {"From", name.isEmpty() ? addr : name + " " + addr});
            fields.add(new String[] {SIGNATURE_HEADER,
                "valid; signer=" + signer.toMailAddress() + "; display name not verified"});
        } else {
            fields.add(new String[] {SIGNATURE_HEADER, "none; anonymous"});
        }
        return new Message(fields, m.body()).encode();
    }

    /**
     * The display-name part of a From value, or "" (the address part is
     * discarded). Quoted anew unless it is plain words or encoded words, so
     * that it cannot be read as an address of its own, as in
     * {@code tg1other@tegami, <tg1signer@tegami>}.
     */
    static String displayName(String from) {
        if (from == null) {
            return "";
        }
        int lt = from.lastIndexOf('<');
        String n = lt < 0 ? "" : from.substring(0, lt).replace("\"", "").replace("\\", "").trim();
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9'
                    || " \t!#$%&'*+-/=?^_`{|}~".indexOf(c) >= 0)) {
                return "\"" + n + "\"";
            }
        }
        return n;
    }
}
