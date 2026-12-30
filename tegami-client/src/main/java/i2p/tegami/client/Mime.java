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

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.InvalidAddressException;

/**
 * The MIME the applications need (RFC 2045-2047, 2183, 2231): composing a
 * plain text mail with attachments, and reading back the headers, the text
 * and the attachments of a received one.
 *
 * <p>Reading is defensive: whatever arrives is shown as plain text, never as
 * HTML; an HTML-only mail is shown with its tags removed. Nesting and the
 * number of parts are bounded.
 */
public final class Mime {
    static final int MAX_DEPTH = 8;
    static final int MAX_PARTS = 200;
    /** Longest header of a part read; the rest of it is ignored. */
    static final int MAX_HEADER = 256 * 1024;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss Z",
            Locale.ENGLISH);

    private Mime() {
    }

    /** A file to attach. */
    public record Attachment(String name, String type, byte[] data) {
    }

    // ---- composing

    /**
     * Makes an RFC 5322 message.
     *
     * @param fromName display name for {@code From}, or {@code null}
     * @param from sender address ({@code tg1...@tegami}), or {@code null} for anonymous mail
     */
    public static byte[] compose(String fromName, String from, String to, String subject, String text,
            List<Attachment> attachments, long now, SecureRandom random) {
        return compose(fromName, from, List.of(to), List.of(), Map.of(), subject, text, attachments, now, random);
    }

    /**
     * As above, to several.
     *
     * @param to addresses ({@code tg1...@tegami}); none leaves the header out, as for {@code cc}
     * @param more other headers, ASCII and without line ends
     */
    static byte[] compose(String fromName, String from, List<String> to, List<String> cc, Map<String, String> more,
            String subject, String text, List<Attachment> attachments, long now, SecureRandom random) {
        StringBuilder h = new StringBuilder();
        if (from != null) {
            h.append("From: ").append(mailbox(fromName, from)).append("\r\n");
        }
        addressHeader(h, "To", to);
        addressHeader(h, "Cc", cc);
        more.forEach((k, v) -> h.append(k).append(": ").append(v.replace("> <", ">\r\n <")).append("\r\n"));
        h.append("Subject: ").append(encodeHeader(subject == null ? "" : subject)).append("\r\n");
        h.append("Date: ").append(DATE.format(Instant.ofEpochMilli(now).atOffset(ZoneOffset.UTC))).append("\r\n");
        h.append("MIME-Version: 1.0\r\n");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String body = text == null ? "" : text.replace("\r\n", "\n").replace("\r", "\n").replace("\n", "\r\n");
        if (attachments.isEmpty()) {
            Bytes.append(out, ascii(h));
            textPart(out, body);
            return out.toByteArray();
        }
        byte[] b = new byte[12];
        random.nextBytes(b);
        String boundary = "tegami-" + Bytes.toHex(b);
        h.append("Content-Type: multipart/mixed; boundary=\"").append(boundary).append("\"\r\n");
        Bytes.append(out, ascii(h));
        Bytes.append(out, ascii("\r\nThis is a multipart message in MIME format.\r\n"));
        Bytes.append(out, ascii("--" + boundary + "\r\n"));
        textPart(out, body);
        for (Attachment a : attachments) {
            Bytes.append(out, ascii("\r\n--" + boundary + "\r\n"));
            String type = a.type() == null || !a.type().matches("[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+")
                    ? "application/octet-stream" : a.type().toLowerCase(Locale.ROOT);
            Bytes.append(out, ascii("Content-Type: " + type + "\r\n"));
            Bytes.append(out, ascii("Content-Disposition: attachment; " + filenameParam(a.name()) + "\r\n"));
            Bytes.append(out, ascii("Content-Transfer-Encoding: base64\r\n\r\n"));
            Bytes.append(out, ascii(Base64.getMimeEncoder(76, new byte[] {'\r', '\n'}).encodeToString(a.data())));
            Bytes.append(out, ascii("\r\n"));
        }
        Bytes.append(out, ascii("--" + boundary + "--\r\n"));
        return out.toByteArray();
    }

    /** One address on a line, or a long list would make a line longer than mail allows. */
    private static void addressHeader(StringBuilder h, String name, List<String> addresses) {
        if (!addresses.isEmpty()) {
            h.append(name).append(": <").append(String.join(">,\r\n <", addresses)).append(">\r\n");
        }
    }

    private static void textPart(ByteArrayOutputStream out, String body) {
        boolean plain = isAscii(body);
        for (String line : body.split("\r\n", -1)) {
            if (line.length() > 900) {
                plain = false;
            }
        }
        if (plain) {
            Bytes.append(out, ascii("Content-Type: text/plain; charset=US-ASCII\r\n"
                    + "Content-Transfer-Encoding: 7bit\r\n\r\n" + body));
        } else {
            Bytes.append(out, ascii("Content-Type: text/plain; charset=UTF-8\r\n"
                    + "Content-Transfer-Encoding: base64\r\n\r\n"
                    + Base64.getMimeEncoder(76, new byte[] {'\r', '\n'})
                            .encodeToString(body.getBytes(StandardCharsets.UTF_8))));
        }
    }

    private static String mailbox(String name, String address) {
        if (name == null || name.isBlank()) {
            return "<" + address + ">";
        }
        String n = name.replaceAll("[\\r\\n]", " ").strip();
        if (!isAscii(n)) {
            return encodeHeader(n) + " <" + address + ">";
        }
        return "\"" + n.replace("\\", "\\\\").replace("\"", "\\\"") + "\" <" + address + ">";
    }

    /** A header value, as RFC 2047 encoded words if it is not plain ASCII. */
    public static String encodeHeader(String value) {
        String v = value.replaceAll("[\\r\\n]+", " ");
        if (isAscii(v) && !v.contains("=?")) {
            return v;
        }
        StringBuilder b = new StringBuilder();
        int start = 0;
        while (start < v.length()) {
            int end = start;
            int bytes = 0;
            while (end < v.length()) {
                int cp = v.codePointAt(end);
                int n = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
                if (bytes + n > 45) {
                    break;
                }
                bytes += n;
                end += Character.charCount(cp);
            }
            if (b.length() > 0) {
                b.append("\r\n ");
            }
            b.append("=?UTF-8?B?").append(Base64.getEncoder().encodeToString(
                    v.substring(start, end).getBytes(StandardCharsets.UTF_8))).append("?=");
            start = end;
        }
        return b.toString();
    }

    private static String filenameParam(String name) {
        String n = name == null || name.isBlank() ? "attachment" : name.replaceAll("[\\r\\n\"\\\\/]", "_");
        if (isAscii(n)) {
            return "filename=\"" + n + "\"";
        }
        StringBuilder b = new StringBuilder("filename*=UTF-8''");
        for (byte x : n.getBytes(StandardCharsets.UTF_8)) {
            int c = x & 0xFF;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || "-._~".indexOf(c) >= 0) {
                b.append((char) c);
            } else {
                b.append('%').append(String.format("%02X", c));
            }
        }
        return b.toString();
    }

    private static boolean isAscii(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x7F || (c < 0x20 && c != '\r' && c != '\n' && c != '\t')) {
                return false;
            }
        }
        return true;
    }

    private static byte[] ascii(CharSequence s) {
        return s.toString().getBytes(StandardCharsets.US_ASCII);
    }

    // ---- reading

    /** What an application shows of a message. */
    public record Parsed(String from, String to, String cc, String subject, String date, String text,
            List<AttachmentInfo> attachments) {
    }

    /** An attachment, without its content. */
    public record AttachmentInfo(int index, String name, String type, int size) {
    }

    /** The body is a range of the whole message: copies would take its size again for each level of nesting. */
    private record Part(Map<String, String> headers, byte[] raw, int from, int to) {
        String header(String name) {
            return headers.get(name.toLowerCase(Locale.ROOT));
        }
    }

    private record Leaf(String type, String charset, String name, boolean attachment, byte[] data) {
    }

    private static final Pattern ADDRESS = Pattern.compile("(?i)(?<![a-z0-9])tg1[a-z2-7]{60}(?![a-z0-9])");

    /**
     * The Tegami addresses named in a To or Cc header, without the domain, each
     * once. Whoever wrote the mail chose them.
     *
     * @param header the value, or {@code null} for none
     */
    public static List<String> addresses(String header) {
        Set<String> out = new LinkedHashSet<>();
        if (header != null) {
            Matcher m = ADDRESS.matcher(header);
            while (m.find()) {
                try {
                    out.add(Address.parseAny(m.group()).toString()); // old mail names old ones
                } catch (InvalidAddressException e) {
                    // mistyped, or part of a name
                }
            }
        }
        return List.copyOf(out);
    }

    public static Parsed parse(byte[] raw) {
        Part top = part(raw, 0, raw.length);
        List<Leaf> leaves = new ArrayList<>();
        walk(top, 0, leaves);
        String text = null;
        String html = null;
        List<AttachmentInfo> atts = new ArrayList<>();
        for (Leaf l : leaves) {
            if (!l.attachment() && l.type().equals("text/plain") && text == null) {
                text = decodeText(l.data(), l.charset());
            } else if (!l.attachment() && l.type().equals("text/html") && html == null) {
                html = decodeText(l.data(), l.charset());
            } else if (l.attachment() || !l.type().startsWith("multipart/")) {
                atts.add(new AttachmentInfo(atts.size(), l.name() == null ? "attachment-" + (atts.size() + 1)
                        : l.name(), l.type(), l.data().length));
            }
        }
        if (text == null) {
            text = html == null ? "" : stripHtml(html);
        }
        return new Parsed(decodeHeader(top.header("from")), decodeHeader(top.header("to")),
                decodeHeader(top.header("cc")), decodeHeader(top.header("subject")), top.header("date"), text, atts);
    }

    /** The content of attachment {@code index} as listed by {@link #parse}, or {@code null}. */
    public static byte[] attachment(byte[] raw, int index) {
        List<Leaf> leaves = new ArrayList<>();
        walk(part(raw, 0, raw.length), 0, leaves);
        boolean seenText = false;
        boolean seenHtml = false;
        int n = 0;
        for (Leaf l : leaves) {
            if (!l.attachment() && l.type().equals("text/plain") && !seenText) {
                seenText = true;
            } else if (!l.attachment() && l.type().equals("text/html") && !seenHtml) {
                seenHtml = true;
            } else if (l.attachment() || !l.type().startsWith("multipart/")) {
                if (n++ == index) {
                    return l.data();
                }
            }
        }
        return null;
    }

    private static void walk(Part p, int depth, List<Leaf> out) {
        if (out.size() >= MAX_PARTS) {
            return;
        }
        Map<String, String> ct = params(p.header("content-type"));
        String type = ct.getOrDefault("", "text/plain").toLowerCase(Locale.ROOT);
        if (type.startsWith("multipart/") && depth < MAX_DEPTH && ct.containsKey("boundary")) {
            for (int[] child : split(p, ct.get("boundary"))) {
                walk(part(p.raw(), child[0], child[1]), depth + 1, out);
            }
            return;
        }
        Map<String, String> cd = params(p.header("content-disposition"));
        String name = cd.containsKey("filename") ? cd.get("filename") : ct.get("name");
        boolean att = cd.getOrDefault("", "").equalsIgnoreCase("attachment") || (name != null && !type.startsWith("text/"));
        byte[] data = decodeBody(java.util.Arrays.copyOfRange(p.raw(), p.from(), p.to()), p.header("content-transfer-encoding"));
        out.add(new Leaf(type, ct.get("charset"), name == null ? null : shown(decodeHeader(name)), att, data));
    }

    /**
     * A file name without control characters, those that turn the direction of
     * writing among them: with one, {@code photo[RLO]gnp.html} looks like
     * {@code photolmth.png}.
     */
    private static String shown(String name) {
        return name.replaceAll("[\\p{Cc}\\u061C\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]", "_");
    }

    private static Part part(byte[] raw, int from, int to) {
        int split = -1;
        int skip = 0;
        for (int i = from; i < to; i++) {
            if (raw[i] == '\n' && i + 1 < to && raw[i + 1] == '\n') {
                split = i;
                skip = 2;
                break;
            }
            if (raw[i] == '\r' && i + 3 < to && raw[i + 1] == '\n' && raw[i + 2] == '\r'
                    && raw[i + 3] == '\n') {
                split = i;
                skip = 4;
                break;
            }
        }
        if (to > from && (raw[from] == '\n' || (raw[from] == '\r' && to > from + 1 && raw[from + 1] == '\n'))) {
            split = from; // no headers at all
            skip = raw[from] == '\n' ? 1 : 2;
        }
        String head = new String(raw, from, Math.min(MAX_HEADER, (split < 0 ? to : split) - from),
                StandardCharsets.ISO_8859_1);
        Map<String, StringBuilder> lines = new LinkedHashMap<>();
        StringBuilder last = null;
        for (String line : head.split("\r?\n", -1)) {
            if (line.isEmpty()) {
                continue;
            }
            if ((line.charAt(0) == ' ' || line.charAt(0) == '\t') && last != null) {
                last.append(' ').append(line.strip());
                continue;
            }
            int c = line.indexOf(':');
            if (c <= 0) {
                continue;
            }
            // the first field of a name counts; the folds of a later one go with it
            last = new StringBuilder(line.substring(c + 1).strip());
            lines.putIfAbsent(line.substring(0, c).strip().toLowerCase(Locale.ROOT), last);
        }
        Map<String, String> h = new LinkedHashMap<>();
        lines.forEach((k, v) -> h.put(k, v.toString()));
        return new Part(h, raw, split < 0 ? to : split + skip, to);
    }

    /** Where the parts between {@code --boundary} lines begin and end, without the preamble and epilogue. */
    private static List<int[]> split(Part p, String boundary) {
        byte[] body = p.raw();
        List<int[]> parts = new ArrayList<>();
        byte[] delim = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
        int start = -1;
        int i = p.from();
        while (i <= p.to() - delim.length && parts.size() < MAX_PARTS) {
            boolean lineStart = i == p.from() || body[i - 1] == '\n';
            if (lineStart && matches(body, i, delim)) {
                if (start >= 0) {
                    int end = i;
                    if (end > start && body[end - 1] == '\n') {
                        end--;
                    }
                    if (end > start && body[end - 1] == '\r') {
                        end--;
                    }
                    parts.add(new int[] {start, Math.max(start, end)});
                }
                int after = i + delim.length;
                if (after + 1 < p.to() && body[after] == '-' && body[after + 1] == '-') {
                    return parts;
                }
                while (after < p.to() && body[after] != '\n') {
                    after++;
                }
                start = after + 1;
                i = start;
                continue;
            }
            i++;
        }
        if (start >= 0 && start <= p.to()) {
            parts.add(new int[] {start, p.to()});
        }
        return parts;
    }

    private static boolean matches(byte[] b, int at, byte[] what) {
        for (int k = 0; k < what.length; k++) {
            if (b[at + k] != what[k]) {
                return false;
            }
        }
        return true;
    }

    /** A header value with parameters: the value under "", the parameters by lower-case name. */
    static Map<String, String> params(String value) {
        Map<String, String> m = new LinkedHashMap<>();
        if (value == null) {
            return m;
        }
        List<String> items = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"') {
                quoted = !quoted;
                cur.append(c);
            } else if (c == '\\' && quoted && i + 1 < value.length()) {
                cur.append(value.charAt(++i));
            } else if (c == ';' && !quoted) {
                items.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        items.add(cur.toString());
        m.put("", items.get(0).strip());
        Map<String, StringBuilder> continued = new LinkedHashMap<>();
        for (int k = 1; k < items.size(); k++) {
            String it = items.get(k);
            int eq = it.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String name = it.substring(0, eq).strip().toLowerCase(Locale.ROOT);
            String v = it.substring(eq + 1).strip();
            if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
                v = v.substring(1, v.length() - 1);
            }
            // RFC 2231: name*0*=..., name*1*=..., name*=charset''value
            if (name.matches(".+\\*\\d+\\*?")) {
                String base = name.substring(0, name.indexOf('*'));
                continued.computeIfAbsent(base + "*", x -> new StringBuilder()).append(v);
                continue;
            }
            m.put(name, v);
        }
        for (Map.Entry<String, StringBuilder> e : continued.entrySet()) {
            m.putIfAbsent(e.getKey(), e.getValue().toString());
        }
        for (String k : new ArrayList<>(m.keySet())) {
            if (k.endsWith("*")) {
                String decoded = decode2231(m.remove(k));
                if (decoded != null) {
                    m.put(k.substring(0, k.length() - 1), decoded);
                }
            }
        }
        return m;
    }

    private static String decode2231(String v) {
        int a = v.indexOf('\'');
        int b = a < 0 ? -1 : v.indexOf('\'', a + 1);
        Charset cs = StandardCharsets.UTF_8;
        String data = v;
        if (b > a) {
            cs = charset(v.substring(0, a));
            data = v.substring(b + 1);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < data.length(); i++) {
            char c = data.charAt(i);
            if (c == '%' && i + 2 < data.length()) {
                try {
                    out.write(Integer.parseInt(data.substring(i + 1, i + 3), 16));
                    i += 2;
                    continue;
                } catch (NumberFormatException e) {
                    // literal %
                }
            }
            out.write(c & 0xFF);
        }
        return new String(out.toByteArray(), cs);
    }

    /** Decodes RFC 2047 encoded words in a header value; {@code null} stays {@code null}. */
    public static String decodeHeader(String v) {
        if (v == null) {
            return null;
        }
        StringBuilder b = new StringBuilder();
        int i = 0;
        boolean lastWasWord = false;
        while (i < v.length()) {
            int s = v.indexOf("=?", i);
            if (s < 0) {
                b.append(v.substring(i));
                break;
            }
            int q1 = v.indexOf('?', s + 2);
            int q2 = q1 < 0 ? -1 : v.indexOf('?', q1 + 1);
            int e = q2 < 0 ? -1 : v.indexOf("?=", q2 + 1);
            if (e < 0) {
                b.append(v.substring(i));
                break;
            }
            String between = v.substring(i, s);
            if (!(lastWasWord && between.isBlank())) {
                b.append(between);
            }
            String cs = v.substring(s + 2, q1);
            String enc = v.substring(q1 + 1, q2);
            String text = v.substring(q2 + 1, e);
            String decoded = null;
            try {
                byte[] bytes;
                if (enc.equalsIgnoreCase("B")) {
                    bytes = Base64.getMimeDecoder().decode(text);
                } else if (enc.equalsIgnoreCase("Q")) {
                    bytes = qp(text.replace('_', ' ').getBytes(StandardCharsets.ISO_8859_1));
                } else {
                    bytes = null;
                }
                if (bytes != null) {
                    decoded = new String(bytes, charset(cs));
                }
            } catch (IllegalArgumentException ex) {
                decoded = null;
            }
            if (decoded == null) {
                b.append(v, s, e + 2);
                lastWasWord = false;
            } else {
                b.append(decoded);
                lastWasWord = true;
            }
            i = e + 2;
        }
        return b.toString();
    }

    private static byte[] decodeBody(byte[] body, String cte) {
        String c = cte == null ? "" : cte.strip().toLowerCase(Locale.ROOT);
        if (c.equals("base64")) {
            try {
                return Base64.getMimeDecoder().decode(body);
            } catch (IllegalArgumentException e) {
                return body;
            }
        }
        if (c.equals("quoted-printable")) {
            return qp(body);
        }
        return body;
    }

    /** Quoted-printable decoding; soft line breaks are removed. */
    static byte[] qp(byte[] in) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(in.length);
        for (int i = 0; i < in.length; i++) {
            byte b = in[i];
            if (b == '=') {
                if (i + 1 < in.length && in[i + 1] == '\n') {
                    i += 1;
                    continue;
                }
                if (i + 2 < in.length && in[i + 1] == '\r' && in[i + 2] == '\n') {
                    i += 2;
                    continue;
                }
                if (i + 2 < in.length) {
                    int hi = Character.digit(in[i + 1], 16);
                    int lo = Character.digit(in[i + 2], 16);
                    if (hi >= 0 && lo >= 0) {
                        out.write(hi * 16 + lo);
                        i += 2;
                        continue;
                    }
                }
            }
            out.write(b);
        }
        return out.toByteArray();
    }

    private static String decodeText(byte[] data, String cs) {
        return new String(data, charset(cs)).replace("\r\n", "\n");
    }

    private static Charset charset(String name) {
        if (name == null || name.isBlank()) {
            return StandardCharsets.UTF_8; // ASCII is a subset; 8-bit mail without a charset is usually UTF-8
        }
        try {
            return Charset.forName(name.strip());
        } catch (IllegalArgumentException e) {
            return StandardCharsets.UTF_8;
        }
    }

    /**
     * The text of an HTML mail, without its tags, scripts and styles. Goes
     * through the text once: regular expressions took a time that grew with
     * the square of the length for tags that are never closed.
     */
    static String stripHtml(String html) {
        StringBuilder t = new StringBuilder(html.length());
        int i = 0;
        while (i < html.length()) {
            char c = html.charAt(i);
            int end = c == '<' ? html.indexOf('>', i) : -1;
            if (c == '<' && end < 0) {
                t.append(html, i, html.length()); // no tag closes any more
                break;
            }
            if (c != '<') {
                t.append(c);
                i++;
                continue;
            }
            int n = i + 1;
            while (n < end && (html.charAt(n) == '/' || Character.isLetterOrDigit(html.charAt(n)))) {
                n++;
            }
            String tag = html.substring(i + 1, Math.min(n, i + 12)).toLowerCase(Locale.ROOT);
            i = end + 1;
            if (tag.equals("br") || tag.equals("br/")) {
                t.append('\n');
            } else if (tag.equals("/p")) {
                t.append("\n\n");
            } else if (tag.equals("script") || tag.equals("style")) {
                String close = "</" + tag;
                while (i < html.length() && !html.regionMatches(true, i, close, 0, close.length())) {
                    i++;
                }
            }
        }
        return t.toString().replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&#39;", "'").replace("&amp;", "&").strip();
    }
}
