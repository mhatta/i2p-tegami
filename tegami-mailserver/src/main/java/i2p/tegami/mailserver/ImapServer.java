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

import java.io.Closeable;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The local IMAP server for reading (spec 11): IMAP4rev1 as mail programs
 * use it, with STARTTLS (and no login before it), IDLE, UIDPLUS, MOVE,
 * UNSELECT, NAMESPACE, ID, ENABLE and SPECIAL-USE. {@code \Seen} and
 * {@code \Deleted} are the backend's to keep: many programs mark a mail as
 * deleted and send EXPUNGE only much later, over another connection. The
 * other flags last as long as the connection.
 */
public final class ImapServer implements Closeable {
    static final int MAX_LITERAL = SmtpServer.MAX_MESSAGE + 64 * 1024;
    static final long IDLE_CHECK_MS = 15_000;
    /** Before the login only names and passwords come as literals. */
    static final int MAX_LITERAL_BEFORE_LOGIN = 8 * 1024;
    static final int MAX_LITERALS = 100;
    private static final DateTimeFormatter INTERNALDATE =
            DateTimeFormatter.ofPattern("dd-MMM-yyyy HH:mm:ss Z", Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter SEARCH_DATE = DateTimeFormatter.ofPattern("d-MMM-yyyy", Locale.ROOT);

    private final MailBackend backend;
    private final Tls tls;
    private final Listener listener;

    public ImapServer(int port, MailBackend backend, Tls tls) throws IOException {
        this.backend = backend;
        this.tls = tls;
        this.listener = new Listener("IMAP", port, c -> new Session(c).run());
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

    /** A message of the selected folder, as this connection knows it. */
    private static final class View {
        static final String DELETED = "\\Deleted";
        final MailBackend.Entry entry;
        boolean seen;
        final Set<String> flags = new LinkedHashSet<>();

        View(MailBackend.Entry entry) {
            this.entry = entry;
            this.seen = entry.seen();
            setDeleted(entry.deleted());
        }

        boolean deleted() {
            return flags.contains(DELETED);
        }

        void setDeleted(boolean deleted) {
            if (deleted) {
                flags.add(DELETED);
            } else {
                flags.remove(DELETED);
            }
        }

        long uid() {
            return entry.uid();
        }
    }

    /** A protocol error in a command: answered with BAD. */
    private static final class Bad extends Exception {
        private static final long serialVersionUID = 1L;

        Bad(String message) {
            super(message);
        }
    }

    /** The arguments of a command: text with literals in it. */
    private static final class Args {
        private final List<Object> segs;
        private int si;
        private int ci;

        Args(List<Object> segs) {
            this.segs = segs;
        }

        private boolean atLiteral() {
            return si < segs.size() && segs.get(si) instanceof byte[];
        }

        int peek() {
            while (si < segs.size()) {
                Object s = segs.get(si);
                if (s instanceof byte[]) {
                    return -2;
                }
                String t = (String) s;
                if (ci < t.length()) {
                    return t.charAt(ci);
                }
                si++;
                ci = 0;
            }
            return -1;
        }

        private void next() {
            ci++;
        }

        void skipSpaces() {
            while (peek() == ' ') {
                next();
            }
        }

        boolean atEnd() {
            skipSpaces();
            return peek() == -1;
        }

        /** An atom, with any [section] and <partial> in it. */
        String atom() throws Bad {
            skipSpaces();
            StringBuilder b = new StringBuilder();
            int depth = 0;
            while (true) {
                int c = peek();
                if (c < 0 || (depth == 0 && (c == ' ' || c == '(' || c == ')'))) {
                    break;
                }
                if (c == '[') {
                    depth++;
                } else if (c == ']') {
                    depth--;
                }
                b.append((char) c);
                next();
            }
            if (b.length() == 0) {
                throw new Bad("argument missing");
            }
            return b.toString();
        }

        /** An atom, a quoted string or a literal, as bytes. */
        byte[] bytes() throws Bad {
            skipSpaces();
            int c = peek();
            if (c == -2) {
                byte[] l = (byte[]) segs.get(si);
                si++;
                ci = 0;
                return l;
            }
            if (c == '"') {
                next();
                StringBuilder b = new StringBuilder();
                while (true) {
                    int d = peek();
                    if (d < 0) {
                        throw new Bad("unterminated string");
                    }
                    next();
                    if (d == '"') {
                        break;
                    }
                    if (d == '\\') {
                        d = peek();
                        if (d < 0) {
                            throw new Bad("unterminated string");
                        }
                        next();
                    }
                    b.append((char) d);
                }
                return b.toString().getBytes(StandardCharsets.UTF_8);
            }
            return atom().getBytes(StandardCharsets.UTF_8);
        }

        String string() throws Bad {
            return new String(bytes(), StandardCharsets.UTF_8);
        }

        /** {@code (a b c)}, or one item. */
        List<String> list() throws Bad {
            skipSpaces();
            List<String> out = new ArrayList<>();
            if (peek() != '(') {
                out.add(atom());
                return out;
            }
            next();
            while (true) {
                skipSpaces();
                int c = peek();
                if (c == ')') {
                    next();
                    return out;
                }
                if (c == -1) {
                    throw new Bad("unterminated list");
                }
                out.add(c == '"' || c == -2 ? string() : atom());
            }
        }

        boolean take(char c) {
            skipSpaces();
            if (peek() == c) {
                next();
                return true;
            }
            return false;
        }

        boolean nextIsLiteral() {
            skipSpaces();
            peek();
            return atLiteral();
        }
    }

    private final class Session {
        private final Conn c;
        private MailBackend.Account account;
        private MailBackend.Folder folder;
        private boolean readOnly;
        private final List<View> views = new ArrayList<>();
        private int failures;

        Session(Conn c) {
            this.c = c;
        }

        private String capabilities() {
            return "IMAP4rev1 LITERAL+ IDLE UIDPLUS MOVE UNSELECT NAMESPACE ID ENABLE SPECIAL-USE "
                    + (c.tls() ? "AUTH=PLAIN" : "STARTTLS LOGINDISABLED");
        }

        void run() throws IOException {
            c.line("* OK [CAPABILITY " + capabilities() + "] Tegami IMAP ready");
            while (true) {
                String line = c.readLine();
                if (line == null) {
                    return;
                }
                List<Object> segs = new ArrayList<>();
                if (!readCommand(line, segs)) {
                    return;
                }
                Args a = new Args(segs);
                String tag;
                try {
                    tag = a.atom();
                } catch (Bad e) {
                    c.line("* BAD empty command");
                    continue;
                }
                try {
                    String cmd = a.atom().toUpperCase(Locale.ROOT);
                    if (account != null) {
                        backend.activity();
                    }
                    if (!command(tag, cmd, a)) {
                        return;
                    }
                } catch (Bad e) {
                    c.line(tag + " BAD " + e.getMessage());
                } catch (MailBackend.MailException e) {
                    c.line(tag + " NO " + SmtpServer.oneLine(e.getMessage()));
                }
            }
        }

        /** Reads the literals a command line announces; false if the connection should end. */
        private boolean readCommand(String line, List<Object> segs) throws IOException {
            String cur = line;
            int total = 0;
            while (true) {
                int open = cur.endsWith("}") ? cur.lastIndexOf('{') : -1;
                if (open < 0) {
                    segs.add(cur);
                    return true;
                }
                String n = cur.substring(open + 1, cur.length() - 1);
                boolean plus = n.endsWith("+");
                int len;
                try {
                    len = Integer.parseInt(plus ? n.substring(0, n.length() - 1) : n);
                } catch (NumberFormatException e) {
                    segs.add(cur);
                    return true;
                }
                int most = account == null ? MAX_LITERAL_BEFORE_LOGIN : MAX_LITERAL;
                if (len < 0 || len > most - total || segs.size() >= 2 * MAX_LITERALS) {
                    c.line("* BYE literal too large");
                    return false;
                }
                total += len;
                if (!plus) {
                    c.line("+ Ready");
                }
                segs.add(cur.substring(0, open));
                segs.add(c.read(len));
                cur = c.readLine();
                if (cur == null) {
                    return false;
                }
            }
        }

        /** One command; false to close the connection. */
        private boolean command(String tag, String cmd, Args a) throws IOException, Bad, MailBackend.MailException {
            switch (cmd) {
                case "CAPABILITY" -> {
                    c.line("* CAPABILITY " + capabilities());
                    c.line(tag + " OK CAPABILITY completed");
                }
                case "NOOP", "CHECK" -> {
                    if (folder != null) {
                        sync();
                    }
                    c.line(tag + " OK " + cmd + " completed");
                }
                case "LOGOUT" -> {
                    c.line("* BYE Tegami IMAP closing");
                    c.line(tag + " OK LOGOUT completed");
                    return false;
                }
                case "STARTTLS" -> {
                    if (c.tls()) {
                        c.line(tag + " BAD TLS is on already");
                    } else if (c.pending()) {
                        c.line("* BYE Nothing may follow STARTTLS before the handshake");
                        return false;
                    } else {
                        c.line(tag + " OK Begin TLS negotiation now");
                        c.startTls(tls.context());
                    }
                }
                case "LOGIN" -> {
                    String user = a.string();
                    String pass = a.string();
                    return login(tag, user, pass);
                }
                case "AUTHENTICATE" -> {
                    String mech = a.atom().toUpperCase(Locale.ROOT);
                    if (!mech.equals("PLAIN")) {
                        c.line(tag + " NO PLAIN only");
                        return true;
                    }
                    if (!c.tls()) {
                        c.line(tag + " NO [PRIVACYREQUIRED] Use STARTTLS first");
                        return true;
                    }
                    String resp = a.atEnd() ? null : a.atom();
                    if (resp == null) {
                        c.line("+ ");
                        resp = c.readLine();
                    }
                    if (resp == null || resp.equals("*")) {
                        c.line(tag + " BAD cancelled");
                        return true;
                    }
                    String[] f;
                    try {
                        f = new String(Base64.getDecoder().decode(resp.trim()), StandardCharsets.UTF_8).split("\0", -1);
                    } catch (IllegalArgumentException e) {
                        throw new Bad("bad base64");
                    }
                    if (f.length != 3) {
                        throw new Bad("bad PLAIN response");
                    }
                    return login(tag, f[1], f[2]);
                }
                case "ENABLE" -> {
                    c.line("* ENABLED");
                    c.line(tag + " OK ENABLE completed");
                }
                case "ID" -> {
                    c.line("* ID NIL");
                    c.line(tag + " OK ID completed");
                }
                default -> {
                    if (account == null) {
                        c.line(tag + " NO Log in first");
                        return true;
                    }
                    authenticated(tag, cmd, a);
                }
            }
            return true;
        }

        private boolean login(String tag, String user, String pass) throws IOException {
            if (!c.tls()) {
                c.line(tag + " NO [PRIVACYREQUIRED] Use STARTTLS first");
                return true;
            }
            if (account != null) {
                c.line(tag + " BAD Logged in already");
                return true;
            }
            try {
                account = backend.login(user, pass);
            } catch (MailBackend.MailException e) {
                c.line(tag + " NO [UNAVAILABLE] " + SmtpServer.oneLine(e.getMessage()));
                return true;
            }
            if (account == null) {
                c.line(tag + " NO [AUTHENTICATIONFAILED] Wrong address or application password");
                if (++failures >= 3) {
                    c.line("* BYE Too many failures");
                    return false;
                }
                return true;
            }
            backend.activity();
            c.line(tag + " OK [CAPABILITY " + capabilities() + "] Logged in");
            return true;
        }

        private void authenticated(String tag, String cmd, Args a) throws IOException, Bad, MailBackend.MailException {
            switch (cmd) {
                case "SELECT", "EXAMINE" -> select(tag, a.string(), cmd.equals("EXAMINE"));
                case "LIST", "LSUB" -> list(tag, cmd, a.string(), a.string());
                case "STATUS" -> status(tag, a.string(), a.list());
                case "NAMESPACE" -> {
                    c.line("* NAMESPACE ((\"\" \"/\")) NIL NIL");
                    c.line(tag + " OK NAMESPACE completed");
                }
                case "SUBSCRIBE", "UNSUBSCRIBE" -> {
                    a.string();
                    c.line(tag + " OK " + cmd + " completed");
                }
                case "CREATE", "DELETE", "RENAME" -> c.line(tag + " NO Tegami has only its own folders");
                case "APPEND" -> append(tag, a);
                case "IDLE" -> idle(tag);
                default -> {
                    if (folder == null) {
                        c.line(tag + " BAD Select a folder first");
                        return;
                    }
                    selected(tag, cmd, a);
                }
            }
        }

        private void selected(String tag, String cmd, Args a) throws IOException, Bad, MailBackend.MailException {
            boolean uid = false;
            if (cmd.equals("UID")) {
                uid = true;
                cmd = a.atom().toUpperCase(Locale.ROOT);
            }
            switch (cmd) {
                case "FETCH" -> fetch(tag, uid, a);
                case "STORE" -> store(tag, uid, a);
                case "SEARCH" -> search(tag, uid, a);
                case "COPY", "MOVE" -> copy(tag, uid, cmd.equals("MOVE"), a);
                case "EXPUNGE" -> {
                    if (readOnly) {
                        c.line(tag + " NO Read-only");
                        return;
                    }
                    Set<Integer> only = uid ? set(a.atom(), true) : null;
                    expunge(only, true);
                    c.line(tag + " OK EXPUNGE completed");
                }
                case "CLOSE", "UNSELECT" -> {
                    if (uid) {
                        throw new Bad("no UID " + cmd);
                    }
                    if (cmd.equals("CLOSE") && !readOnly) {
                        expunge(null, false);
                    }
                    folder = null;
                    views.clear();
                    c.line(tag + " OK " + cmd + " completed");
                }
                default -> c.line(tag + " BAD unknown command " + cmd);
            }
        }

        // ---- folders

        private void select(String tag, String name, boolean examine) throws IOException, MailBackend.MailException {
            MailBackend.Folder f = account.folder(name);
            folder = null;
            views.clear();
            if (f == null) {
                c.line(tag + " NO No such folder");
                return;
            }
            folder = f;
            readOnly = examine;
            for (MailBackend.Entry e : f.entries()) {
                views.add(new View(e));
            }
            c.line("* FLAGS (\\Answered \\Flagged \\Deleted \\Seen \\Draft)");
            c.line("* OK [PERMANENTFLAGS (\\Seen \\Deleted)] Flags");
            c.line("* " + views.size() + " EXISTS");
            c.line("* 0 RECENT");
            for (int i = 0; i < views.size(); i++) {
                if (!views.get(i).seen) {
                    c.line("* OK [UNSEEN " + (i + 1) + "] First unseen");
                    break;
                }
            }
            c.line("* OK [UIDVALIDITY " + f.uidValidity() + "] UIDs valid");
            c.line("* OK [UIDNEXT " + f.uidNext() + "] Predicted next UID");
            c.line(tag + " OK [" + (examine ? "READ-ONLY" : "READ-WRITE") + "] " + (examine ? "EXAMINE" : "SELECT")
                    + " completed");
        }

        private void list(String tag, String cmd, String ref, String pattern) throws IOException {
            if (pattern.isEmpty()) {
                c.line("* " + cmd + " (\\Noselect) \"/\" \"\"");
                c.line(tag + " OK " + cmd + " completed");
                return;
            }
            String p = ref + pattern;
            for (String f : account.folders()) {
                if (matches(p, f)) {
                    String attrs = "\\HasNoChildren";
                    if (cmd.equals("LIST")) {
                        if (f.equals("Sent")) {
                            attrs += " \\Sent";
                        } else if (f.equals("Trash")) {
                            attrs += " \\Trash";
                        }
                    }
                    c.line("* " + cmd + " (" + attrs + ") \"/\" " + quote(f));
                }
            }
            c.line(tag + " OK " + cmd + " completed");
        }

        private boolean matches(String pattern, String name) {
            boolean inbox = name.equalsIgnoreCase("INBOX");
            return glob(inbox ? pattern.toUpperCase(Locale.ROOT) : pattern, inbox ? "INBOX" : name);
        }

        /** {@code *} is anything, {@code %} anything but the hierarchy separator; no regular expression. */
        private boolean glob(String pattern, String name) {
            boolean[] at = new boolean[name.length() + 1]; // the pattern so far matches the first i characters
            at[0] = true;
            for (int k = 0; k < pattern.length(); k++) {
                char c = pattern.charAt(k);
                boolean[] next = new boolean[at.length];
                for (int i = 0; i < at.length; i++) {
                    if (c == '*' || c == '%') {
                        next[i] = at[i] || i > 0 && next[i - 1] && (c == '*' || name.charAt(i - 1) != '/');
                    } else {
                        next[i] = i > 0 && at[i - 1] && name.charAt(i - 1) == c;
                    }
                }
                at = next;
            }
            return at[name.length()];
        }

        private void status(String tag, String name, List<String> items) throws IOException, MailBackend.MailException {
            MailBackend.Folder f = account.folder(name);
            if (f == null) {
                c.line(tag + " NO No such folder");
                return;
            }
            List<MailBackend.Entry> es = f.entries();
            Out o = new Out().raw("* STATUS").string(f.name()).open();
            for (String i : items) {
                String u = i.toUpperCase(Locale.ROOT);
                switch (u) {
                    case "MESSAGES" -> o.raw(u).number(es.size());
                    case "RECENT" -> o.raw(u).number(0);
                    case "UIDNEXT" -> o.raw(u).number(f.uidNext());
                    case "UIDVALIDITY" -> o.raw(u).number(f.uidValidity());
                    case "UNSEEN" -> o.raw(u).number(es.stream().filter(e -> !e.seen()).count());
                    default -> {
                        c.line(tag + " BAD unknown STATUS item " + i);
                        return;
                    }
                }
            }
            c.write(o.close().bytes());
            c.line("");
            c.line(tag + " OK STATUS completed");
        }

        private void append(String tag, Args a) throws IOException, Bad, MailBackend.MailException {
            String name = a.string();
            if (a.take('(')) {
                while (!a.take(')')) {
                    a.atom();
                }
            }
            if (!a.nextIsLiteral() && a.peek() == '"') {
                a.string(); // date-time
            }
            byte[] msg = a.bytes();
            MailBackend.Folder f = account.folder(name);
            if (f == null) {
                c.line(tag + " NO [TRYCREATE] No such folder");
                return;
            }
            long uid = f.append(msg);
            if (uid < 0) {
                c.line(tag + " NO Mail cannot be stored in " + f.name());
            } else if (uid == 0) {
                c.line(tag + " OK APPEND completed (Tegami keeps its own copy)");
            } else {
                c.line(tag + " OK [APPENDUID " + f.uidValidity() + " " + uid + "] APPEND completed");
            }
        }

        private void idle(String tag) throws IOException, MailBackend.MailException {
            c.line("+ idling");
            long nextCheck = System.currentTimeMillis() + IDLE_CHECK_MS;
            c.setTimeout(1000);
            try {
                while (true) {
                    String l;
                    try {
                        l = c.readLine();
                    } catch (SocketTimeoutException e) {
                        l = "";
                    }
                    if (l == null) {
                        return;
                    }
                    if (l.trim().equalsIgnoreCase("DONE")) {
                        break;
                    }
                    if (System.currentTimeMillis() >= nextCheck) {
                        nextCheck = System.currentTimeMillis() + IDLE_CHECK_MS;
                        backend.activity();
                        if (folder != null) {
                            sync();
                        }
                    }
                }
            } finally {
                c.setTimeout(30 * 60_000);
            }
            c.line(tag + " OK IDLE terminated");
        }

        /** Tells the client what changed in the folder since it last looked. */
        private void sync() throws IOException, MailBackend.MailException {
            List<MailBackend.Entry> now = folder.entries();
            Map<Long, MailBackend.Entry> byUid = new HashMap<>();
            for (MailBackend.Entry e : now) {
                byUid.put(e.uid(), e);
            }
            for (int i = views.size() - 1; i >= 0; i--) {
                if (!byUid.containsKey(views.get(i).uid())) {
                    views.remove(i);
                    c.write("* " + (i + 1) + " EXPUNGE\r\n");
                }
            }
            long max = views.isEmpty() ? 0 : views.get(views.size() - 1).uid();
            boolean added = false;
            for (MailBackend.Entry e : now) {
                if (e.uid() > max) {
                    views.add(new View(e));
                    added = true;
                }
            }
            for (int i = 0; i < views.size(); i++) {
                View v = views.get(i);
                MailBackend.Entry e = byUid.get(v.uid());
                if (e != null && (e.seen() != v.seen || e.deleted() != v.deleted())) {
                    v.seen = e.seen();
                    v.setDeleted(e.deleted());
                    c.write("* " + (i + 1) + " FETCH (FLAGS " + flags(v) + ")\r\n");
                }
            }
            if (added) {
                c.write("* " + views.size() + " EXISTS\r\n");
            }
            c.flush();
        }

        // ---- messages

        /** The positions (0-based) a sequence or UID set names. */
        private Set<Integer> set(String spec, boolean uid) throws Bad {
            Set<Integer> out = new TreeSet<>();
            if (views.isEmpty()) {
                return out;
            }
            long star = uid ? views.get(views.size() - 1).uid() : views.size();
            for (String r : spec.split(",")) {
                String[] ends = r.split(":", 2);
                long a = number(ends[0], star);
                long b = ends.length > 1 ? number(ends[1], star) : a;
                long lo = Math.min(a, b);
                long hi = Math.max(a, b);
                for (int i = 0; i < views.size(); i++) {
                    long k = uid ? views.get(i).uid() : i + 1;
                    if (k >= lo && k <= hi) {
                        out.add(i);
                    }
                }
            }
            return out;
        }

        private long number(String s, long star) throws Bad {
            if (s.equals("*")) {
                return star;
            }
            try {
                long n = Long.parseLong(s);
                if (n < 1) {
                    throw new Bad("bad number " + s);
                }
                return n;
            } catch (NumberFormatException e) {
                throw new Bad("bad set " + s);
            }
        }

        private String flags(View v) {
            List<String> f = new ArrayList<>();
            if (v.seen) {
                f.add("\\Seen");
            }
            f.addAll(v.flags);
            return "(" + String.join(" ", f) + ")";
        }

        private void fetch(String tag, boolean uid, Args a) throws IOException, Bad, MailBackend.MailException {
            Set<Integer> which = set(a.atom(), uid);
            List<String> items = a.list();
            List<String> expanded = new ArrayList<>();
            for (String i : items) {
                switch (i.toUpperCase(Locale.ROOT)) {
                    case "ALL" -> expanded.addAll(List.of("FLAGS", "INTERNALDATE", "RFC822.SIZE", "ENVELOPE"));
                    case "FAST" -> expanded.addAll(List.of("FLAGS", "INTERNALDATE", "RFC822.SIZE"));
                    case "FULL" -> expanded.addAll(List.of("FLAGS", "INTERNALDATE", "RFC822.SIZE", "ENVELOPE", "BODY"));
                    default -> expanded.add(i);
                }
            }
            if (uid && expanded.stream().noneMatch(i -> i.equalsIgnoreCase("UID"))) {
                expanded.add(0, "UID");
            }
            for (int i : which) {
                View v = views.get(i);
                byte[] content = null;
                MimeTree.Part tree = null;
                boolean markSeen = false;
                Out o = new Out().raw("* " + (i + 1) + " FETCH").open();
                for (String item : expanded) {
                    String u = item.toUpperCase(Locale.ROOT);
                    if (u.equals("UID")) {
                        o.raw("UID").number(v.uid());
                    } else if (u.equals("FLAGS")) {
                        continue; // last, after a body fetch may have set \Seen
                    } else if (u.equals("INTERNALDATE")) {
                        o.raw("INTERNALDATE").string(INTERNALDATE.format(Instant.ofEpochMilli(v.entry.internalDate())));
                    } else if (u.equals("RFC822.SIZE")) {
                        o.raw("RFC822.SIZE").number(v.entry.size());
                    } else {
                        if (content == null) {
                            content = folder.content(v.entry.id());
                            tree = MimeTree.parse(content);
                        }
                        if (u.equals("ENVELOPE")) {
                            o.raw("ENVELOPE");
                            MimeTree.envelope(tree, o);
                        } else if (u.equals("BODYSTRUCTURE") || u.equals("BODY")) {
                            o.raw(u);
                            MimeTree.bodystructure(tree, o);
                        } else if (u.equals("RFC822")) {
                            o.raw("RFC822").literal(content);
                            markSeen = true;
                        } else if (u.equals("RFC822.HEADER")) {
                            o.raw("RFC822.HEADER").literal(MimeTree.section(tree, "HEADER"));
                        } else if (u.equals("RFC822.TEXT")) {
                            o.raw("RFC822.TEXT").literal(MimeTree.section(tree, "TEXT"));
                            markSeen = true;
                        } else if (u.startsWith("BODY[") || u.startsWith("BODY.PEEK[")) {
                            boolean peek = u.startsWith("BODY.PEEK[");
                            int open = item.indexOf('[');
                            int close = item.lastIndexOf(']');
                            if (close < open) {
                                throw new Bad("bad section " + item);
                            }
                            String section = item.substring(open + 1, close);
                            byte[] data = MimeTree.section(tree, section);
                            if (data == null) {
                                data = new byte[0];
                            }
                            String partial = item.substring(close + 1);
                            String label = "BODY[" + section.toUpperCase(Locale.ROOT) + "]";
                            if (partial.startsWith("<") && partial.endsWith(">")) {
                                String[] p = partial.substring(1, partial.length() - 1).split("\\.");
                                try {
                                    int start = Integer.parseInt(p[0]);
                                    int len = p.length > 1 ? Integer.parseInt(p[1]) : Integer.MAX_VALUE;
                                    int from = Math.min(start, data.length);
                                    int to = (int) Math.min((long) from + len, data.length);
                                    data = java.util.Arrays.copyOfRange(data, from, to);
                                    label += "<" + start + ">";
                                } catch (NumberFormatException e) {
                                    throw new Bad("bad partial " + partial);
                                }
                            }
                            o.raw(label).literal(data);
                            markSeen |= !peek;
                        } else {
                            throw new Bad("unknown FETCH item " + item);
                        }
                    }
                }
                if (markSeen && !v.seen && !readOnly) {
                    folder.setSeen(v.entry.id(), true);
                    v.seen = true;
                }
                if (markSeen || expanded.stream().anyMatch(x -> x.equalsIgnoreCase("FLAGS"))) {
                    o.raw("FLAGS").raw(flags(v));
                }
                c.write(o.close().bytes());
                c.write("\r\n");
            }
            c.line(tag + " OK FETCH completed");
        }

        private void store(String tag, boolean uid, Args a) throws IOException, Bad, MailBackend.MailException {
            Set<Integer> which = set(a.atom(), uid);
            String op = a.atom().toUpperCase(Locale.ROOT);
            boolean silent = op.endsWith(".SILENT");
            if (silent) {
                op = op.substring(0, op.length() - ".SILENT".length());
            }
            List<String> flags = new ArrayList<>();
            while (!a.atEnd()) {
                flags.addAll(a.list());
            }
            if (readOnly) {
                c.line(tag + " NO Read-only");
                return;
            }
            if (!op.equals("FLAGS") && !op.equals("+FLAGS") && !op.equals("-FLAGS")) {
                throw new Bad("FLAGS, +FLAGS or -FLAGS");
            }
            Set<String> given = new LinkedHashSet<>();
            for (String f : flags) {
                given.add(canonical(f));
            }
            for (int i : which) {
                View v = views.get(i);
                boolean seen = switch (op) {
                    case "FLAGS" -> given.contains("\\Seen");
                    case "+FLAGS" -> v.seen || given.contains("\\Seen");
                    default -> v.seen && !given.contains("\\Seen");
                };
                if (seen != v.seen) {
                    folder.setSeen(v.entry.id(), seen);
                    v.seen = seen;
                }
                boolean deleted = v.deleted();
                Set<String> others = new HashSet<>(given);
                others.remove("\\Seen");
                switch (op) {
                    case "FLAGS" -> {
                        v.flags.clear();
                        v.flags.addAll(others);
                    }
                    case "+FLAGS" -> v.flags.addAll(others);
                    default -> v.flags.removeAll(others);
                }
                if (v.deleted() != deleted) {
                    folder.setDeleted(v.entry.id(), v.deleted()); // if it is removed at once, sync() will say so
                }
                if (!silent) {
                    c.write("* " + (i + 1) + " FETCH (" + (uid ? "UID " + v.uid() + " " : "") + "FLAGS " + flags(v)
                            + ")\r\n");
                }
            }
            c.line(tag + " OK STORE completed");
        }

        private String canonical(String flag) {
            for (String f : List.of("\\Seen", "\\Deleted", "\\Flagged", "\\Answered", "\\Draft")) {
                if (f.equalsIgnoreCase(flag)) {
                    return f;
                }
            }
            return flag;
        }

        private void copy(String tag, boolean uid, boolean move, Args a) throws IOException, Bad, MailBackend.MailException {
            Set<Integer> which = set(a.atom(), uid);
            String dest = a.string();
            MailBackend.Folder to = account.folder(dest);
            if (to == null) {
                c.line(tag + " NO [TRYCREATE] No such folder");
                return;
            }
            if (move && readOnly) {
                c.line(tag + " NO Read-only");
                return;
            }
            List<Long> from = new ArrayList<>();
            List<Long> got = new ArrayList<>();
            for (int i : which) {
                long n = folder.copyTo(views.get(i).entry.id(), to.name());
                if (n < 0) {
                    c.line(tag + " NO Mail cannot be put in " + to.name());
                    return;
                }
                from.add(views.get(i).uid());
                got.add(n);
            }
            String copyuid = from.isEmpty() ? "" : "[COPYUID " + to.uidValidity() + " " + join(from) + " " + join(got) + "] ";
            if (!move) {
                c.line(tag + " OK " + copyuid + "COPY completed");
                return;
            }
            if (!copyuid.isEmpty()) {
                c.line("* OK " + copyuid.trim());
            }
            List<Integer> desc = new ArrayList<>(which);
            for (int k = desc.size() - 1; k >= 0; k--) {
                int i = desc.get(k);
                folder.expunge(views.get(i).entry.id());
                views.remove(i);
                c.write("* " + (i + 1) + " EXPUNGE\r\n");
            }
            c.line(tag + " OK MOVE completed");
        }

        private String join(List<Long> l) {
            StringBuilder b = new StringBuilder();
            for (Long x : l) {
                if (b.length() > 0) {
                    b.append(',');
                }
                b.append(x);
            }
            return b.toString();
        }

        /**
         * Removes the messages marked \Deleted (of {@code only}, if given), telling the client if {@code tell}. One whose
         * mark was taken away elsewhere stays, even if this connection does not know of it yet: it was put back.
         */
        private void expunge(Set<Integer> only, boolean tell) throws IOException, MailBackend.MailException {
            if (views.stream().noneMatch(View::deleted)) {
                return;
            }
            Set<Long> kept = new HashSet<>();
            for (MailBackend.Entry e : folder.entries()) {
                if (!e.deleted()) {
                    kept.add(e.uid());
                }
            }
            for (int i = views.size() - 1; i >= 0; i--) {
                View v = views.get(i);
                if (v.deleted() && (only == null || only.contains(i))) {
                    if (kept.contains(v.uid())) {
                        v.setDeleted(false);
                        if (tell) {
                            c.write("* " + (i + 1) + " FETCH (FLAGS " + flags(v) + ")\r\n");
                        }
                        continue;
                    }
                    folder.expunge(v.entry.id());
                    views.remove(i);
                    if (tell) {
                        c.write("* " + (i + 1) + " EXPUNGE\r\n");
                    }
                }
            }
        }

        // ---- SEARCH

        private void search(String tag, boolean uid, Args a) throws IOException, Bad, MailBackend.MailException {
            List<Object> keys = new ArrayList<>();
            while (!a.atEnd()) {
                keys.add(searchToken(a));
            }
            if (!keys.isEmpty() && keys.get(0) instanceof String s && s.equalsIgnoreCase("CHARSET")) {
                keys.remove(0);
                if (!keys.isEmpty()) {
                    keys.remove(0);
                }
            }
            Map<Integer, byte[]> cache = new HashMap<>();
            StringBuilder out = new StringBuilder("* SEARCH");
            for (int i = 0; i < views.size(); i++) {
                int[] pos = {0};
                boolean all = true;
                while (pos[0] < keys.size()) {
                    all &= match(keys, pos, i, cache);
                }
                if (all) {
                    out.append(' ').append(uid ? views.get(i).uid() : i + 1);
                }
            }
            c.line(out.toString());
            c.line(tag + " OK SEARCH completed");
        }

        /** A search key: a string, or a list of them for a parenthesized group. */
        private Object searchToken(Args a) throws Bad {
            a.skipSpaces();
            if (a.peek() == '(') {
                a.take('(');
                List<Object> group = new ArrayList<>();
                while (!a.take(')')) {
                    if (a.atEnd()) {
                        throw new Bad("unterminated group");
                    }
                    group.add(searchToken(a));
                }
                return group;
            }
            return a.string();
        }

        @SuppressWarnings("unchecked")
        private boolean match(List<Object> keys, int[] pos, int i, Map<Integer, byte[]> cache)
                throws Bad, MailBackend.MailException {
            if (pos[0] >= keys.size()) {
                throw new Bad("search key missing");
            }
            Object k = keys.get(pos[0]++);
            if (k instanceof List<?> group) {
                int[] p = {0};
                boolean all = true;
                while (p[0] < group.size()) {
                    all &= match((List<Object>) group, p, i, cache);
                }
                return all;
            }
            View v = views.get(i);
            String key = ((String) k).toUpperCase(Locale.ROOT);
            switch (key) {
                case "ALL", "OLD" -> {
                    return true;
                }
                case "NEW", "RECENT" -> {
                    return false;
                }
                case "SEEN" -> {
                    return v.seen;
                }
                case "UNSEEN" -> {
                    return !v.seen;
                }
                case "DELETED", "FLAGGED", "ANSWERED", "DRAFT" -> {
                    return v.flags.contains(canonical("\\" + key));
                }
                case "UNDELETED", "UNFLAGGED", "UNANSWERED", "UNDRAFT" -> {
                    return !v.flags.contains(canonical("\\" + key.substring(2)));
                }
                case "NOT" -> {
                    return !match(keys, pos, i, cache);
                }
                case "OR" -> {
                    boolean x = match(keys, pos, i, cache);
                    boolean y = match(keys, pos, i, cache);
                    return x || y;
                }
                case "UID" -> {
                    return set(arg(keys, pos), true).contains(i);
                }
                case "LARGER" -> {
                    return v.entry.size() > Long.parseLong(arg(keys, pos));
                }
                case "SMALLER" -> {
                    return v.entry.size() < Long.parseLong(arg(keys, pos));
                }
                case "SINCE", "BEFORE", "ON", "SENTSINCE", "SENTBEFORE", "SENTON" -> {
                    LocalDate d;
                    try {
                        d = LocalDate.parse(arg(keys, pos), SEARCH_DATE);
                    } catch (DateTimeParseException e) {
                        throw new Bad("bad date");
                    }
                    LocalDate m = Instant.ofEpochMilli(v.entry.internalDate()).atZone(ZoneOffset.UTC).toLocalDate();
                    return key.endsWith("SINCE") ? !m.isBefore(d) : key.endsWith("BEFORE") ? m.isBefore(d) : m.equals(d);
                }
                case "FROM", "TO", "CC", "BCC", "SUBJECT" -> {
                    String want = arg(keys, pos).toLowerCase(Locale.ROOT);
                    String h = MimeTree.parse(content(i, cache)).header(key.equals("SUBJECT") ? "Subject"
                            : key.charAt(0) + key.substring(1).toLowerCase(Locale.ROOT));
                    return h != null && h.toLowerCase(Locale.ROOT).contains(want);
                }
                case "HEADER" -> {
                    String name = arg(keys, pos);
                    String want = arg(keys, pos).toLowerCase(Locale.ROOT);
                    String h = MimeTree.parse(content(i, cache)).header(name);
                    return h != null && h.toLowerCase(Locale.ROOT).contains(want);
                }
                case "BODY", "TEXT" -> {
                    String want = arg(keys, pos).toLowerCase(Locale.ROOT);
                    return new String(content(i, cache), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT).contains(want);
                }
                default -> {
                    if (!key.isEmpty() && (Character.isDigit(key.charAt(0)) || key.charAt(0) == '*')) {
                        return set(key, false).contains(i);
                    }
                    throw new Bad("unknown search key " + k);
                }
            }
        }

        private String arg(List<Object> keys, int[] pos) throws Bad {
            if (pos[0] >= keys.size() || !(keys.get(pos[0]) instanceof String s)) {
                throw new Bad("search argument missing");
            }
            pos[0]++;
            return s;
        }

        private byte[] content(int i, Map<Integer, byte[]> cache) throws MailBackend.MailException {
            byte[] b = cache.get(i);
            if (b == null) {
                b = folder.content(views.get(i).entry.id());
                cache.put(i, b);
            }
            return b;
        }

        private String quote(String s) {
            return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        }
    }
}
