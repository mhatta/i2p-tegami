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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The MIME structure of a message, as far as IMAP needs it: headers, the body
 * of each part, ENVELOPE and BODYSTRUCTURE (RFC 3501, 7.4.2), and body
 * sections such as {@code 1.2}, {@code HEADER.FIELDS (SUBJECT)} or
 * {@code 2.MIME}. Messages that do not parse are shown as one plain part.
 */
final class MimeTree {
    static final int MAX_DEPTH = 16;
    static final int MAX_PARTS = 200;
    /** Longest header of a part looked into. */
    static final int MAX_HEADER = 256 * 1024;

    /** A part: its bytes, where its body starts, its headers and children. */
    static final class Part {
        final byte[] raw;
        final int bodyStart;
        final List<String[]> headers;
        final String type;
        final String subtype;
        final Map<String, String> params;
        final List<Part> children = new ArrayList<>();
        Part message; // for message/rfc822

        Part(byte[] raw, boolean defaultDigest) {
            this.raw = raw;
            int[] split = splitHeader(raw);
            this.bodyStart = split[1];
            this.headers = headers(new String(raw, 0, Math.min(MAX_HEADER, split[0]), StandardCharsets.ISO_8859_1));
            String ct = header("Content-Type");
            String t = defaultDigest ? "message/rfc822" : "text/plain";
            Map<String, String> p = new LinkedHashMap<>();
            if (ct != null) {
                String[] f = ct.split(";", 2);
                if (f[0].contains("/")) {
                    t = f[0].trim().toLowerCase(Locale.ROOT);
                }
                if (f.length > 1) {
                    p = params(f[1]);
                }
            } else {
                p.put("charset", "us-ascii");
            }
            this.type = t.substring(0, t.indexOf('/'));
            this.subtype = t.substring(t.indexOf('/') + 1);
            this.params = p;
        }

        String header(String name) {
            for (String[] h : headers) {
                if (h[0].equalsIgnoreCase(name)) {
                    return h[1];
                }
            }
            return null;
        }

        byte[] header() {
            return Arrays.copyOfRange(raw, 0, bodyStart);
        }

        byte[] body() {
            return Arrays.copyOfRange(raw, bodyStart, raw.length);
        }
    }

    static Part parse(byte[] message) {
        int[] budget = {MAX_PARTS};
        return parse(message, 0, false, budget);
    }

    private static Part parse(byte[] raw, int depth, boolean digest, int[] budget) {
        Part p = new Part(raw, digest);
        if (--budget[0] < 0 || depth >= MAX_DEPTH) {
            return p;
        }
        if (p.type.equals("multipart") && p.params.containsKey("boundary")) {
            for (byte[] child : split(p.body(), p.params.get("boundary"))) {
                if (budget[0] <= 0) {
                    break; // the parts beyond the limit are left out
                }
                p.children.add(parse(child, depth + 1, p.subtype.equals("digest"), budget));
            }
        } else if (p.type.equals("message") && p.subtype.equals("rfc822")) {
            p.message = parse(p.body(), depth + 1, false, budget);
        }
        return p;
    }

    /** {end of the header, start of the body}. */
    private static int[] splitHeader(byte[] b) {
        for (int i = 0; i < b.length; i++) {
            if (b[i] == '\n') {
                if (i + 1 < b.length && b[i + 1] == '\n') {
                    return new int[] {i + 1, i + 2};
                }
                if (i + 2 < b.length && b[i + 1] == '\r' && b[i + 2] == '\n') {
                    return new int[] {i + 1, i + 3};
                }
            }
            if (i == 0 && (b[0] == '\n' || b[0] == '\r')) {
                int s = b[0] == '\r' && b.length > 1 && b[1] == '\n' ? 2 : 1;
                return new int[] {0, s};
            }
        }
        return new int[] {b.length, b.length};
    }

    private static List<String[]> headers(String block) {
        List<String[]> out = new ArrayList<>();
        StringBuilder cur = null;
        for (String line : block.split("\r?\n")) {
            if (!line.isEmpty() && (line.charAt(0) == ' ' || line.charAt(0) == '\t') && cur != null) {
                cur.append(' ').append(line.trim());
                continue;
            }
            if (cur != null) {
                add(out, cur.toString());
            }
            cur = new StringBuilder(line);
        }
        if (cur != null) {
            add(out, cur.toString());
        }
        return out;
    }

    private static void add(List<String[]> out, String h) {
        int c = h.indexOf(':');
        if (c > 0) {
            out.add(new String[] {h.substring(0, c).trim(), h.substring(c + 1).trim()});
        }
    }

    static Map<String, String> params(String s) {
        Map<String, String> p = new LinkedHashMap<>();
        for (String f : splitOutsideQuotes(s, ';')) {
            int e = f.indexOf('=');
            if (e > 0) {
                String v = f.substring(e + 1).trim();
                if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
                    v = v.substring(1, v.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\");
                }
                p.put(f.substring(0, e).trim().toLowerCase(Locale.ROOT), v);
            }
        }
        return p;
    }

    private static List<String> splitOutsideQuotes(String s, char sep) {
        List<String> out = new ArrayList<>();
        StringBuilder b = new StringBuilder();
        boolean q = false;
        int angle = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' && (i == 0 || s.charAt(i - 1) != '\\')) {
                q = !q;
            } else if (!q && c == '<') {
                angle++;
            } else if (!q && c == '>' && angle > 0) {
                angle--;
            }
            if (c == sep && !q && angle == 0) {
                out.add(b.toString());
                b.setLength(0);
            } else {
                b.append(c);
            }
        }
        out.add(b.toString());
        return out;
    }

    /** The parts of a multipart body between its boundaries. */
    private static List<byte[]> split(byte[] body, String boundary) {
        byte[] dash = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
        List<byte[]> parts = new ArrayList<>();
        int start = -1;
        int i = 0;
        while (i <= body.length) {
            int eol = indexOf(body, (byte) '\n', i);
            int end = eol < 0 ? body.length : eol;
            int len = end - i;
            if (len > 0 && body[end - 1] == '\r') {
                len--;
            }
            if (len >= dash.length && Arrays.equals(body, i, i + dash.length, dash, 0, dash.length)) {
                boolean last = len >= dash.length + 2 && body[i + dash.length] == '-' && body[i + dash.length + 1] == '-';
                if (start >= 0) {
                    int stop = i;
                    // the line end before a boundary belongs to the boundary
                    if (stop > start && body[stop - 1] == '\n') {
                        stop--;
                        if (stop > start && body[stop - 1] == '\r') {
                            stop--;
                        }
                    }
                    parts.add(Arrays.copyOfRange(body, start, stop));
                }
                if (last) {
                    break;
                }
                start = eol < 0 ? body.length : eol + 1;
            }
            if (eol < 0) {
                break;
            }
            i = eol + 1;
        }
        return parts;
    }

    private static int indexOf(byte[] b, byte v, int from) {
        for (int i = from; i < b.length; i++) {
            if (b[i] == v) {
                return i;
            }
        }
        return -1;
    }

    // ---- sections

    /**
     * The bytes of a section, or {@code null} if there is no such part:
     * {@code ""} (all), {@code HEADER}, {@code TEXT},
     * {@code HEADER.FIELDS (…)}, {@code HEADER.FIELDS.NOT (…)}, and part
     * numbers with an optional {@code .MIME}, {@code .HEADER} or {@code .TEXT}.
     */
    static byte[] section(Part root, String spec) {
        Part p = root;
        boolean top = true;
        String rest = spec;
        while (!rest.isEmpty() && Character.isDigit(rest.charAt(0))) {
            int dot = rest.indexOf('.');
            String num = dot < 0 ? rest : rest.substring(0, dot);
            rest = dot < 0 ? "" : rest.substring(dot + 1);
            int n;
            try {
                n = Integer.parseInt(num);
            } catch (NumberFormatException e) {
                return null;
            }
            Part container = top || p.message == null ? p : p.message;
            if (container.type.equals("multipart")) {
                if (n < 1 || n > container.children.size()) {
                    return null;
                }
                p = container.children.get(n - 1);
            } else if (n != 1) {
                return null;
            } else {
                p = container; // the body of a single-part message is part 1
                if (top) {
                    if (rest.isEmpty()) {
                        return p.body();
                    }
                }
            }
            top = false;
        }
        String up = rest.toUpperCase(Locale.ROOT);
        if (up.isEmpty()) {
            return top ? p.raw : p.body();
        }
        if (up.equals("MIME")) {
            return top ? null : p.header();
        }
        Part m = top ? p : p.message;
        if (m == null) {
            return null;
        }
        if (up.equals("HEADER")) {
            return m.header();
        }
        if (up.equals("TEXT")) {
            return m.body();
        }
        if (up.startsWith("HEADER.FIELDS")) {
            boolean not = up.startsWith("HEADER.FIELDS.NOT");
            int open = up.indexOf('(');
            int close = up.lastIndexOf(')');
            if (open < 0 || close < open) {
                return null;
            }
            List<String> names = new ArrayList<>();
            for (String n : up.substring(open + 1, close).trim().split("\\s+")) {
                if (!n.isEmpty()) {
                    names.add(n.replace("\"", ""));
                }
            }
            return fields(m, names, not);
        }
        return null;
    }

    /** The header lines named (or not named), unfolded as they were, and the empty line. */
    private static byte[] fields(Part p, List<String> names, boolean not) {
        String block = new String(p.raw, 0, p.bodyStart, StandardCharsets.ISO_8859_1);
        StringBuilder out = new StringBuilder();
        boolean keep = false;
        for (String line : block.split("(?<=\n)")) {
            if (line.isEmpty() || line.equals("\r\n") || line.equals("\n")) {
                continue;
            }
            if (line.charAt(0) != ' ' && line.charAt(0) != '\t') {
                int c = line.indexOf(':');
                String n = c > 0 ? line.substring(0, c).trim().toUpperCase(Locale.ROOT) : "";
                keep = names.contains(n) != not;
            }
            if (keep) {
                out.append(line.endsWith("\n") ? line : line + "\r\n");
            }
        }
        out.append("\r\n");
        return out.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    // ---- ENVELOPE and BODYSTRUCTURE

    static void envelope(Part p, Out o) {
        o.open();
        o.nstring(p.header("Date"));
        o.nstring(p.header("Subject"));
        List<String[]> from = addresses(p.header("From"));
        addressList(o, from);
        addressList(o, p.header("Sender") != null ? addresses(p.header("Sender")) : from);
        addressList(o, p.header("Reply-To") != null ? addresses(p.header("Reply-To")) : from);
        addressList(o, addresses(p.header("To")));
        addressList(o, addresses(p.header("Cc")));
        addressList(o, addresses(p.header("Bcc")));
        o.nstring(p.header("In-Reply-To"));
        o.nstring(p.header("Message-ID"));
        o.close();
    }

    private static void addressList(Out o, List<String[]> list) {
        if (list.isEmpty()) {
            o.nil();
            return;
        }
        o.open();
        for (String[] a : list) {
            o.open();
            o.nstring(a[0]);
            o.nil();
            o.nstring(a[1]);
            o.nstring(a[2]);
            o.close();
        }
        o.close();
    }

    /** {display name or null, mailbox, host} for each address of a header. */
    static List<String[]> addresses(String header) {
        List<String[]> out = new ArrayList<>();
        if (header == null) {
            return out;
        }
        for (String a : splitOutsideQuotes(header, ',')) {
            a = a.trim();
            if (a.isEmpty()) {
                continue;
            }
            String name = null;
            String addr = a;
            int lt = a.lastIndexOf('<');
            int gt = a.lastIndexOf('>');
            if (lt >= 0 && gt > lt) {
                addr = a.substring(lt + 1, gt).trim();
                name = a.substring(0, lt).trim();
                if (name.length() >= 2 && name.startsWith("\"") && name.endsWith("\"")) {
                    name = name.substring(1, name.length() - 1).replace("\\\"", "\"");
                }
                if (name.isEmpty()) {
                    name = null;
                }
            }
            int at = addr.lastIndexOf('@');
            out.add(new String[] {name, at < 0 ? addr : addr.substring(0, at), at < 0 ? null : addr.substring(at + 1)});
        }
        return out;
    }

    static void bodystructure(Part p, Out o) {
        o.open();
        if (p.type.equals("multipart") && !p.children.isEmpty()) {
            for (Part c : p.children) {
                bodystructure(c, o);
            }
            o.string(p.subtype.toUpperCase(Locale.ROOT));
        } else {
            o.string(p.type.toUpperCase(Locale.ROOT));
            o.string(p.subtype.toUpperCase(Locale.ROOT));
            if (p.params.isEmpty() || p.type.equals("multipart")) {
                o.nil();
            } else {
                o.open();
                for (Map.Entry<String, String> e : p.params.entrySet()) {
                    o.string(e.getKey().toUpperCase(Locale.ROOT));
                    o.string(e.getValue());
                }
                o.close();
            }
            o.nstring(p.header("Content-ID"));
            o.nstring(p.header("Content-Description"));
            String enc = p.header("Content-Transfer-Encoding");
            o.string(enc == null ? "7BIT" : enc.toUpperCase(Locale.ROOT));
            byte[] body = p.body();
            o.number(body.length);
            if (p.type.equals("message") && p.subtype.equals("rfc822") && p.message != null) {
                envelope(p.message, o);
                bodystructure(p.message, o);
                o.number(lines(body));
            } else if (p.type.equals("text")) {
                o.number(lines(body));
            }
        }
        o.close();
    }

    private static int lines(byte[] b) {
        int n = 0;
        for (byte x : b) {
            if (x == '\n') {
                n++;
            }
        }
        return b.length > 0 && b[b.length - 1] != '\n' ? n + 1 : n;
    }
}
