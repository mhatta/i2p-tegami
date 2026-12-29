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

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

import i2p.tegami.client.ClientConfig;
import i2p.tegami.client.ClientException;
import i2p.tegami.client.ContactEntry;
import i2p.tegami.client.Draft;
import i2p.tegami.client.TegamiClient;
import i2p.tegami.core.Identity;
import i2p.tegami.crypto.DataLock;
import i2p.tegami.crypto.PrivateFile;
import i2p.tegami.transport.RealScheduler;
import i2p.tegami.transport.Scheduler;
import i2p.tegami.transport.Transport;
import i2p.tegami.transport.i2cp.I2cpConfig;

/**
 * What the programs with the web interface share: a {@link TegamiClient}, with
 * the JSON API of the web interface and the servers for mail programs around
 * it. The web server reaches it through {@link #apply}. The router plugin uses
 * nothing else but the constructor and {@link #close}, so that its webapp
 * needs no Tegami class (see its boot package).
 *
 * <p>To the data directory (see {@link ClientConfig}) the engine
 * adds {@code tls/}, the mail servers' certificate, and
 * {@code mail/apppasswords}, and for a moment {@code backup-*.tmp} and
 * {@code restore.tmp}, which are encrypted.
 */
public final class Engine implements Function<Object[], Object[]>, AutoCloseable {
    private static final Logger LOG = Logger.getLogger(Engine.class.getName());

    /** Configuration keys for {@link #Engine(Map)}. */
    public static final String DATA_DIR = "dataDir";
    public static final String BUILTIN_NODES = "builtinNodes";
    public static final String SEND_RATE = "sendRate";
    public static final String VERSION = "version";
    public static final String I2CP = "i2cp";
    /**
     * {@code false} if the web server checks who asks by itself; then the status does not give the token away
     * (tegami-mail, which has no console's protection around it).
     */
    public static final String TOKEN_IN_STATUS = "tokenInStatus";
    /** Prefix of I2CP session options passed through, e.g. {@code i2cp.option.inbound.length}. */
    public static final String I2CP_OPTION = "i2cp.option.";

    /**
     * Desktop polling interval ({@code POLL_INTERVAL}; one hour on Android). The same whether or not anybody
     * is there: a shorter one while the user is active would tell the storage nodes when that is.
     */
    static final Duration POLL = Duration.ofMinutes(2);

    private final DataLock lock;
    private final TegamiClient client;
    private final Path dataDir;
    private final Scheduler scheduler;
    private final long sendRate;
    private final String version;
    private final SecureRandom random = new SecureRandom();
    private final String token;
    private final boolean tokenInStatus;
    private final Api api;
    private boolean closed;

    /**
     * Starts the engine in the router. Keys: {@value #DATA_DIR},
     * {@value #BUILTIN_NODES}, {@value #SEND_RATE} (bytes a second, 0 for no
     * limit), {@value #VERSION}, and optionally {@value #I2CP} (host:port;
     * inside the router the I2P library connects internally) and I2CP
     * session options under {@value #I2CP_OPTION}.
     *
     * @throws DataLock.InUseException if another program uses the data directory
     */
    public Engine(Map<String, String> config) throws IOException {
        this(new ClientConfig(Path.of(config.get(DATA_DIR)), Path.of(config.get(BUILTIN_NODES)),
                Long.parseLong(config.getOrDefault(SEND_RATE, "0")), POLL, ClientConfig.AutoLock.STORE), new RealScheduler(4),
                config.getOrDefault(VERSION, "dev"), Boolean.parseBoolean(config.getOrDefault(TOKEN_IN_STATUS, "true")));
        I2cpConfig hostPort = I2cpConfig.parse(config.getOrDefault(I2CP, "127.0.0.1:7654"));
        Map<String, String> options = new HashMap<>();
        options.put("inbound.nickname", "Tegami");
        options.put("outbound.nickname", "Tegami");
        for (Map.Entry<String, String> e : config.entrySet()) {
            if (e.getKey().startsWith(I2CP_OPTION)) {
                options.put(e.getKey().substring(I2CP_OPTION.length()), e.getValue());
            }
        }
        I2cpConfig i2cp = new I2cpConfig(hostPort.host(), hostPort.port(), options);
        startMailServers(Integer.parseInt(config.getOrDefault(SMTP_PORT, "2525")),
                Integer.parseInt(config.getOrDefault(IMAP_PORT, "1143")));
        client.connect(i2cp);
    }

    /** For tests: the node runs on {@code transport} at once. */
    Engine(ClientConfig config, Scheduler scheduler, Transport transport) throws IOException {
        this(config, scheduler, "test", true);
        client.startNode(transport);
    }

    private Engine(ClientConfig config, Scheduler scheduler, String version, boolean tokenInStatus)
            throws IOException {
        this.lock = DataLock.take(config.dataDir());
        this.client = new TegamiClient(config, scheduler);
        this.dataDir = config.dataDir();
        this.scheduler = scheduler;
        this.sendRate = config.sendRate();
        this.version = version;
        this.tokenInStatus = tokenInStatus;
        byte[] t = new byte[16];
        random.nextBytes(t);
        this.token = HexFormat.of().formatHex(t);
        this.appPasswords = new AppPasswords(client.mailDir(), random);
        deleteOldBackups();
        this.api = new Api(this);
    }

    /** What the web interface and the mail programs work on. */
    TegamiClient client() {
        return client;
    }

    String version() {
        return version;
    }

    long sendRate() {
        return sendRate;
    }

    // ---- the web interface's entry point

    /**
     * Handles one API request.
     *
     * @param request {method, path below /api, query string or null, body or null, token header or null}. The body
     *     is bytes, or an InputStream for {@value #BACKUP_UPLOAD}, which is not read at once
     * @return {status (Integer), content type, body, download file name or null}. The body is bytes, or the Path of a
     *     file that the web server deletes once it is sent
     */
    @Override
    public Object[] apply(Object[] request) {
        return api.handle((String) request[0], (String) request[1], (String) request[2],
                request[3] instanceof byte[] b ? b : null, request[3] instanceof InputStream i ? i : null,
                (String) request[4]);
    }

    /** The token that {@link #apply} wants with every request but the status. */
    public String token() {
        return token;
    }

    boolean tokenInStatus() {
        return tokenInStatus;
    }

    // ---- backups

    /** The one request whose body can be of any length: a file, as application/octet-stream. */
    public static final String BACKUP_UPLOAD = "/restore/file";
    /** The backup to be restored, until its password is right. */
    private static final String UPLOADED = "restore.tmp";
    /** A backup until the browser has it, or the end of a program that stopped before that. */
    private static final String MADE = "backup-";

    private void deleteOldBackups() {
        try (DirectoryStream<Path> old = Files.newDirectoryStream(dataDir, MADE + "*.tmp")) {
            Files.deleteIfExists(dataDir.resolve(UPLOADED));
            for (Path p : old) {
                Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            LOG.log(Level.WARNING, "cannot delete a backup that was not finished", e);
        }
    }

    /** A backup in a file of its own, for the web server to send and delete. */
    Path backup(byte[] password, boolean move) throws IOException {
        Path f = Files.createTempFile(dataDir, MADE, ".tmp");
        boolean done = false;
        try {
            try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(f), 1 << 17)) {
                client.backup(password, move, out);
            }
            done = true;
            return f;
        } finally {
            if (!done) {
                Files.deleteIfExists(f);
            }
        }
    }

    /** Keeps an uploaded backup until {@link #restore}. */
    synchronized void takeBackup(InputStream in) throws IOException {
        if (client.status().initialized()) {
            throw new ClientException(ClientException.Reason.ALREADY_SET_UP, "a store exists already");
        }
        Path f = dataDir.resolve(UPLOADED);
        boolean done = false;
        try {
            Files.copy(in, f, StandardCopyOption.REPLACE_EXISTING);
            PrivateFile.restrict(f);
            done = true;
        } finally {
            if (!done) {
                Files.deleteIfExists(f);
            }
        }
    }

    synchronized void restore(byte[] password) throws IOException {
        Path f = dataDir.resolve(UPLOADED);
        if (!Files.exists(f)) {
            throw new ApiException(400, "no file was sent");
        }
        boolean keep = false;
        try (InputStream in = new BufferedInputStream(Files.newInputStream(f), 1 << 17)) {
            client.restore(password, in);
        } catch (ClientException e) {
            keep = e.reason() == ClientException.Reason.WRONG_PASSWORD; // the user can try again
            throw e;
        } finally {
            if (!keep) {
                Files.deleteIfExists(f);
            }
        }
        // they were sealed for the store the backup was made of
        client.setDocument(APP_PASSWORDS, null);
        // mail that came after the backup had numbers, which will be given to other mail: a program that knows
        // the old ones would delete the wrong one, unless it is told to forget them
        for (Identity id : client.identities()) {
            String address = id.address().toString();
            Map<String, Object> d = imapDocument(address);
            if (d.get("validity") instanceof Number before) {
                d.put("validity", Math.max(before.longValue() + 10, Instant.now().getEpochSecond()));
                client.setDocument(imapState(address), d);
            }
        }
        // the one draft of the Android app, which the page would not show
        if (client.document(ANDROID_DRAFT) instanceof Map<?, ?> d) {
            client.saveDraft(androidDraft(d));
            client.setDocument(ANDROID_DRAFT, null);
        }
    }

    private static final String ANDROID_DRAFT = "draft";

    private static Draft androidDraft(Map<?, ?> d) {
        Function<String, String> text = k -> d.get(k) instanceof String s ? s : "";
        boolean signed = !Boolean.FALSE.equals(d.get("signed"));
        TegamiClient.Answered answers = d.get("answers") instanceof List<?> l && l.size() == 2
                ? new TegamiClient.Answered(String.valueOf(l.get(0)), String.valueOf(l.get(1))) : null;
        return new Draft(null, 0, signed ? text.apply("from") : null, signed, text.apply("to"), text.apply("cc"),
                text.apply("bcc"), text.apply("subject"), text.apply("text"), answers);
    }

    // ---- mail programs (spec 11)

    /** Configuration keys of the local SMTP and IMAP ports; 0 turns a server off. */
    public static final String SMTP_PORT = "smtp.port";
    public static final String IMAP_PORT = "imap.port";

    private i2p.tegami.mailserver.SmtpServer smtp;
    private i2p.tegami.mailserver.ImapServer imap;
    private String tlsFingerprint;
    private String mailServerError;
    private final AppPasswords appPasswords;

    /**
     * Starts the local SMTP and IMAP servers on 127.0.0.1; a port in use is
     * reported in the status. 0 leaves a server off; a negative port takes any free one (tests).
     */
    synchronized void startMailServers(int smtpPort, int imapPort) {
        if (smtpPort == 0 && imapPort == 0) {
            return;
        }
        try {
            i2p.tegami.mailserver.Tls tls = i2p.tegami.mailserver.Tls.load(dataDir.resolve("tls"), random);
            PrivateFile.restrict(dataDir.resolve("tls"));
            tlsFingerprint = tls.fingerprint();
            MailGateway g = new MailGateway(this);
            List<String> errors = new ArrayList<>();
            if (smtpPort != 0) {
                try {
                    smtp = new i2p.tegami.mailserver.SmtpServer(Math.max(0, smtpPort), g, tls);
                    smtp.start();
                } catch (IOException e) {
                    errors.add(e.getMessage());
                }
            }
            if (imapPort != 0) {
                try {
                    imap = new i2p.tegami.mailserver.ImapServer(Math.max(0, imapPort), g, tls);
                    imap.start();
                } catch (IOException e) {
                    errors.add(e.getMessage());
                }
            }
            mailServerError = errors.isEmpty() ? null : String.join("; ", errors);
        } catch (IOException e) {
            mailServerError = e.getMessage();
        }
        if (mailServerError != null) {
            LOG.log(Level.WARNING, "mail servers: " + mailServerError);
        }
    }

    /** Ports, certificate fingerprint and error of the mail servers. */
    synchronized Map<String, Object> mailServers() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("smtpPort", smtp == null ? null : smtp.port());
        m.put("imapPort", imap == null ? null : imap.port());
        m.put("fingerprint", tlsFingerprint);
        m.put("error", mailServerError);
        return m;
    }

    /**
     * A login from a mail program: the address of the identity whose
     * application password this is, or {@code null}. Opens the store if it
     * is locked. Wrong passwords slow down as wrong unlocks do.
     */
    String mailLogin(String user, String password) throws IOException {
        String u = user.trim();
        int at = u.indexOf('@');
        if (at >= 0) {
            u = u.substring(0, at);
        }
        String name = u;
        String[] address = new String[1];
        boolean locked = !client.status().unlocked();
        boolean open = client.unlockWithKey(() -> {
            AppPasswords.Opened o = appPasswords.open(password);
            if (o == null) {
                return null;
            }
            if (!o.address().equalsIgnoreCase(name)) {
                Arrays.fill(o.masterKey(), (byte) 0);
                return null;
            }
            address[0] = o.address();
            return o.masterKey();
        });
        if (!open) {
            return null;
        }
        try {
            client.identity(address[0]);
        } catch (ClientException e) {
            dropOldAppPasswords();
            if (locked) {
                client.lock(); // a password that opens nothing must not leave the store open
            }
            return null; // the identity was deleted, or has another address since 0.4.0
        }
        return address[0];
    }

    /** The application passwords by ID: identity, label, created. */
    private static final String APP_PASSWORDS = "apppw_meta";

    /** The IMAP bookkeeping of an identity (UIDs, Trash); see MailGateway. */
    static String imapState(String address) {
        return "imap_" + address;
    }

    /** That bookkeeping; what there was under the address of before 0.4.0 goes on under the new one. */
    Map<String, Object> imapDocument(String address) throws IOException {
        Map<String, Object> d = document(imapState(address));
        i2p.tegami.crypto.Address old = d.isEmpty() ? client.identity(address).oldAddress() : null;
        if (old != null) {
            d = document(imapState(old.toString()));
            if (!d.isEmpty()) {
                client.setDocument(imapState(address), d);
                client.setDocument(imapState(old.toString()), null);
            }
        }
        return d;
    }

    /**
     * Withdraws the application passwords for addresses of before 0.4.0. An
     * address is sealed with its password, so they cannot be taken over, and
     * mail programs have to be set up for the new address anyway.
     */
    void dropOldAppPasswords() throws IOException {
        for (Map<String, Object> p : appPasswords()) {
            if (p.get("identity") instanceof String a && ContactEntry.isOld(a)) {
                deleteAppPassword((String) p.get("id"));
            }
        }
    }

    /** A document of the engine, empty if there is none; a copy that can be changed. */
    @SuppressWarnings("unchecked")
    Map<String, Object> document(String name) throws IOException {
        return client.document(name) instanceof Map<?, ?> m
                ? new LinkedHashMap<>((Map<String, Object>) m) : new LinkedHashMap<>();
    }

    /** A new application password for an identity: {id, identity, label, password}. */
    Map<String, Object> createAppPassword(String address, String label) throws IOException {
        Identity id = client.identity(address);
        String[] made;
        synchronized (this) {
            byte[] mk = client.masterKey();
            try {
                made = appPasswords.add(mk, id.address().toString());
            } finally {
                Arrays.fill(mk, (byte) 0);
            }
            Map<String, Object> all = document(APP_PASSWORDS);
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("identity", id.address().toString());
            meta.put("label", label);
            meta.put("created", scheduler.now());
            all.put(made[0], meta);
            client.setDocument(APP_PASSWORDS, all);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", made[0]);
        out.put("identity", id.address().toString());
        out.put("label", label);
        out.put("password", made[1]);
        return out;
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> appPasswords() throws IOException {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, Object> e : document(APP_PASSWORDS).entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>((Map<String, Object>) e.getValue());
            m.put("id", e.getKey());
            out.add(m);
        }
        return out;
    }

    synchronized void deleteAppPassword(String id) throws IOException {
        Map<String, Object> all = document(APP_PASSWORDS); // refuses while the store is locked
        appPasswords.remove(id);
        all.remove(id);
        client.setDocument(APP_PASSWORDS, all);
    }

    /** Deletes an identity, and what mail programs need for it. */
    void deleteIdentity(String address, byte[] password) throws IOException {
        client.deleteIdentity(address, password);
        for (Map<String, Object> p : appPasswords()) {
            if (address.equals(p.get("identity"))) {
                deleteAppPassword((String) p.get("id"));
            }
        }
        client.setDocument(imapState(address), null);
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            for (java.io.Closeable server : new java.io.Closeable[] {smtp, imap}) {
                if (server != null) {
                    try {
                        server.close();
                    } catch (IOException e) {
                        LOG.log(Level.FINE, "closing a mail server", e);
                    }
                }
            }
        }
        client.close();
        try {
            lock.close();
        } catch (IOException e) {
            LOG.log(Level.FINE, "giving the data directory free", e);
        }
    }
}
