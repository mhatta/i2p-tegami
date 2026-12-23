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

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The local SMTP server for sending (spec 11): EHLO, STARTTLS, AUTH PLAIN and
 * LOGIN (over TLS only), MAIL, RCPT (Tegami addresses only), DATA, RSET,
 * NOOP, QUIT. It relays nothing to the Internet.
 */
public final class SmtpServer implements Closeable {
    /** Largest message taken. */
    public static final int MAX_MESSAGE = 32 * 1024 * 1024;
    static final int MAX_RECIPIENTS = 50;
    private static final Pattern PATH = Pattern.compile("(?i)^(MAIL FROM|RCPT TO):\\s*<([^>]*)>(.*)$");

    private final MailBackend backend;
    private final Tls tls;
    private final Listener listener;

    public SmtpServer(int port, MailBackend backend, Tls tls) throws IOException {
        this.backend = backend;
        this.tls = tls;
        this.listener = new Listener("SMTP", port, this::serve);
    }

    public void start() {
        listener.start();
    }

    public int port() {
        return listener.port();
    }

    @Override
    public void close() throws IOException {
        listener.close();
    }

    private void serve(Conn c) throws IOException {
        c.line("220 tegami ESMTP Tegami");
        MailBackend.Account account = null;
        boolean mail = false;
        List<String> rcpts = new ArrayList<>();
        int failures = 0;
        String line;
        while ((line = c.readLine()) != null) {
            String up = line.toUpperCase(Locale.ROOT);
            String verb = up.split(" ", 2)[0];
            switch (verb) {
                case "EHLO" -> {
                    mail = false;
                    rcpts.clear();
                    c.write("250-tegami\r\n");
                    c.write("250-SIZE " + MAX_MESSAGE + "\r\n");
                    c.write("250-8BITMIME\r\n");
                    c.write(c.tls() ? "250-AUTH PLAIN LOGIN\r\n" : "250-STARTTLS\r\n");
                    c.line("250 ENHANCEDSTATUSCODES");
                }
                case "HELO" -> c.line("250 tegami");
                case "STARTTLS" -> {
                    if (c.tls()) {
                        c.line("503 5.5.1 TLS is on already");
                    } else if (c.pending()) {
                        c.line("421 4.7.0 Nothing may follow STARTTLS before the handshake");
                        return;
                    } else {
                        c.line("220 2.0.0 Go ahead");
                        c.startTls(tls.context());
                        account = null;
                        mail = false;
                        rcpts.clear();
                    }
                }
                case "AUTH" -> {
                    if (!c.tls()) {
                        c.line("530 5.7.0 Use STARTTLS first");
                    } else if (account != null) {
                        c.line("503 5.5.1 Logged in already");
                    } else {
                        String[] cred = credentials(c, line);
                        if (cred == null) {
                            continue;
                        }
                        try {
                            account = backend.login(cred[0], cred[1]);
                        } catch (MailBackend.MailException e) {
                            c.line("454 4.7.0 " + oneLine(e.getMessage()));
                            continue;
                        }
                        if (account == null) {
                            c.line("535 5.7.8 Wrong address or application password");
                            if (++failures >= 3) {
                                c.line("421 4.7.0 Too many failures");
                                return;
                            }
                        } else {
                            backend.activity();
                            c.line("235 2.7.0 Logged in");
                        }
                    }
                }
                case "MAIL" -> {
                    Matcher m = PATH.matcher(line);
                    if (account == null) {
                        c.line("530 5.7.0 Log in first");
                    } else if (mail) {
                        c.line("503 5.5.1 MAIL given already");
                    } else if (!m.matches() || !m.group(1).equalsIgnoreCase("MAIL FROM")) {
                        c.line("501 5.5.4 MAIL FROM:<address>");
                    } else if (tooLarge(m.group(3))) {
                        c.line("552 5.3.4 Message too large");
                    } else {
                        mail = true;
                        rcpts.clear();
                        c.line("250 2.1.0 OK");
                    }
                }
                case "RCPT" -> {
                    Matcher m = PATH.matcher(line);
                    if (!mail) {
                        c.line("503 5.5.1 MAIL first");
                    } else if (!m.matches() || !m.group(1).equalsIgnoreCase("RCPT TO")) {
                        c.line("501 5.5.4 RCPT TO:<address>");
                    } else if (!account.deliverable(m.group(2).trim())) {
                        c.line("550 5.1.1 Only Tegami addresses (tg1…@tegami) can be reached");
                    } else if (rcpts.size() >= MAX_RECIPIENTS) {
                        c.line("452 4.5.3 Too many recipients");
                    } else {
                        rcpts.add(m.group(2).trim());
                        c.line("250 2.1.5 OK");
                    }
                }
                case "DATA" -> {
                    if (!mail || rcpts.isEmpty()) {
                        c.line("503 5.5.1 RCPT first");
                        continue;
                    }
                    c.line("354 End with <CRLF>.<CRLF>");
                    byte[] message = readData(c);
                    if (message == null) {
                        c.line("552 5.3.4 Message too large");
                    } else {
                        backend.activity();
                        try {
                            account.send(List.copyOf(rcpts), message);
                            c.line("250 2.0.0 Queued for Tegami");
                        } catch (MailBackend.MailException e) {
                            c.line("554 5.6.0 " + oneLine(e.getMessage()));
                        }
                    }
                    mail = false;
                    rcpts.clear();
                }
                case "RSET" -> {
                    mail = false;
                    rcpts.clear();
                    c.line("250 2.0.0 OK");
                }
                case "NOOP" -> c.line("250 2.0.0 OK");
                case "VRFY" -> c.line("252 2.5.0 Cannot verify");
                case "QUIT" -> {
                    c.line("221 2.0.0 Bye");
                    return;
                }
                default -> c.line("502 5.5.2 Not implemented");
            }
        }
    }

    private static boolean tooLarge(String params) {
        Matcher m = Pattern.compile("(?i)\\bSIZE=(\\d+)").matcher(params);
        return m.find() && (m.group(1).length() > 10 || Long.parseLong(m.group(1)) > MAX_MESSAGE);
    }

    /** AUTH PLAIN or LOGIN; {user, password}, or {@code null} after answering a bad exchange. */
    private static String[] credentials(Conn c, String line) throws IOException {
        String[] p = line.split(" ");
        String mech = p.length > 1 ? p[1].toUpperCase(Locale.ROOT) : "";
        try {
            if (mech.equals("PLAIN")) {
                String resp = p.length > 2 ? p[2] : prompt(c, "");
                if (resp == null) {
                    return null;
                }
                String[] f = new String(Base64.getDecoder().decode(resp), StandardCharsets.UTF_8).split("\0", -1);
                if (f.length != 3) {
                    c.line("501 5.5.2 Bad PLAIN response");
                    return null;
                }
                return new String[] {f[1], f[2]};
            }
            if (mech.equals("LOGIN")) {
                String u = p.length > 2 ? p[2] : prompt(c, "VXNlcm5hbWU6");
                String w = u == null ? null : prompt(c, "UGFzc3dvcmQ6");
                if (w == null) {
                    return null;
                }
                return new String[] {new String(Base64.getDecoder().decode(u), StandardCharsets.UTF_8),
                    new String(Base64.getDecoder().decode(w), StandardCharsets.UTF_8)};
            }
        } catch (IllegalArgumentException e) {
            c.line("501 5.5.2 Bad base64");
            return null;
        }
        c.line("504 5.5.4 PLAIN or LOGIN");
        return null;
    }

    private static String prompt(Conn c, String challenge) throws IOException {
        c.line("334 " + challenge);
        String r = c.readLine();
        if (r == null || r.equals("*")) {
            c.line("501 5.7.0 Cancelled");
            return null;
        }
        return r.trim();
    }

    /** The message after DATA, without dot stuffing, with CRLF line ends; {@code null} if too large. */
    private static byte[] readData(Conn c) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        boolean over = false;
        byte[] l;
        while ((l = c.readRawLine(MAX_MESSAGE)) != null) {
            if (l.length == 1 && l[0] == '.') {
                return over ? null : b.toByteArray();
            }
            int from = l.length > 0 && l[0] == '.' ? 1 : 0;
            if (b.size() + l.length + 2 > MAX_MESSAGE) {
                over = true;
                continue;
            }
            b.write(l, from, l.length - from);
            b.write('\r');
            b.write('\n');
        }
        throw new IOException("connection closed in DATA");
    }

    static String oneLine(String s) {
        return s == null ? "refused" : s.replaceAll("[\\r\\n]+", " ");
    }
}
