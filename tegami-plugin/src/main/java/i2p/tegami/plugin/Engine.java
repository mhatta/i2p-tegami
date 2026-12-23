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


package i2p.tegami.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

import i2p.tegami.core.Identity;
import i2p.tegami.core.LocalStore;
import i2p.tegami.core.MailClient;
import i2p.tegami.core.MailConfig;
import i2p.tegami.core.MailException;
import i2p.tegami.core.MessageTooLargeException;
import i2p.tegami.core.ReceivedMessage;
import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.store.KdfParameters;
import i2p.tegami.crypto.store.PasswordIncorrectException;
import i2p.tegami.daemon.NodeConfig;
import i2p.tegami.daemon.NodeDaemon;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.transport.RealScheduler;
import i2p.tegami.transport.Scheduler;
import i2p.tegami.transport.Transport;
import i2p.tegami.transport.i2cp.I2cpConfig;
import i2p.tegami.transport.i2cp.I2cpTransport;

/**
 * The plugin's engine: a DHT node in the router and, once the user unlocks
 * the local store, a mail client on it. The web interface reaches it through
 * {@link #apply}, the only entry point besides the constructor and
 * {@link #close}, so that the webapp needs no Tegami class (see the boot
 * package).
 *
 * <pre>
 * dataDir/node/      the DHT node: node.key, destination.txt, dht/, peers.txt
 * dataDir/mail/      the encrypted local store (spec 10)
 * </pre>
 *
 * The data directory is outside the plugin directory, which the router
 * deletes when the plugin is removed.
 */
public final class Engine implements Function<Object[], Object[]>, AutoCloseable {
    private static final System.Logger LOG = System.getLogger(Engine.class.getName());

    /** Configuration keys for {@link #Engine(Map)}. */
    public static final String DATA_DIR = "dataDir";
    public static final String BUILTIN_NODES = "builtinNodes";
    public static final String SEND_RATE = "sendRate";
    public static final String VERSION = "version";
    public static final String I2CP = "i2cp";
    /** Prefix of I2CP session options passed through, e.g. {@code i2cp.option.inbound.length}. */
    public static final String I2CP_OPTION = "i2cp.option.";

    /** Desktop polling interval ({@code POLL_INTERVAL} is decided in M9 for Android). */
    static final Duration POLL = Duration.ofMinutes(5);
    /** How often to ask whether sent mail was delivered, if that is turned on. */
    private static final long DELIVERY_CHECK_MS = 3_600_000;
    static final long RETRY_START_MS = 60_000;
    /** How often to look for peers before publishing a new identity's bundle. */
    static final long PUBLISH_WAIT_MS = 30_000;

    private final Path dataDir;
    private final Path builtinNodes;
    private final Scheduler scheduler;
    private final ProtocolParams params;
    private final MailConfig mailConfig;
    private final Supplier<KdfParameters> kdf;
    private final Duration poll;
    private final long sendRate;
    private final String version;
    private final SecureRandom random = new SecureRandom();
    private final String token;
    private final Api api;

    private NodeDaemon node;
    private String nodeState = "starting";
    private String nodeError;
    private LocalStore store;
    private Folders folders;
    private MailClient mail;
    private final Map<String, Map<String, Object>> summaries = new HashMap<>();
    /** The last {@link #check}. */
    private java.util.concurrent.CompletableFuture<Void> checking =
            java.util.concurrent.CompletableFuture.completedFuture(null);
    /** Sent records whose send is still running. */
    private final java.util.Set<String> inFlight = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private boolean closed;
    /** The session being connected by the start thread, so that close() can end the attempt. */
    private I2cpTransport connecting;
    private Thread starter;
    /** How long close() waits for the start thread, so that the plugin's class loader outlives it. */
    static final long STOP_WAIT_MS = 10_000;

    /**
     * Starts the engine in the router. Keys: {@value #DATA_DIR},
     * {@value #BUILTIN_NODES}, {@value #SEND_RATE} (bytes a second, 0 for no
     * limit), {@value #VERSION}, and optionally {@value #I2CP} (host:port;
     * inside the router the I2P library connects internally) and I2CP
     * session options under {@value #I2CP_OPTION}.
     */
    public Engine(Map<String, String> config) {
        this(Path.of(config.get(DATA_DIR)), Path.of(config.get(BUILTIN_NODES)), new RealScheduler(4),
                ProtocolParams.DEFAULT, MailConfig.DEFAULT, () -> KdfParameters.generateDefault(new SecureRandom()),
                POLL, Long.parseLong(config.getOrDefault(SEND_RATE, "0")), config.getOrDefault(VERSION, "dev"));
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
        Thread t = new Thread(() -> startLoop(i2cp), "Tegami start");
        t.setDaemon(true);
        synchronized (this) {
            starter = t;
        }
        t.start();
    }

    /** For tests: the node runs on {@code transport} at once. */
    Engine(Path dataDir, Path builtinNodes, Scheduler scheduler, Transport transport, ProtocolParams params,
            MailConfig mailConfig, Supplier<KdfParameters> kdf, Duration poll, long sendRate) throws IOException {
        this(dataDir, builtinNodes, scheduler, params, mailConfig, kdf, poll, sendRate, "test");
        startNode(transport);
    }

    private Engine(Path dataDir, Path builtinNodes, Scheduler scheduler, ProtocolParams params,
            MailConfig mailConfig, Supplier<KdfParameters> kdf, Duration poll, long sendRate, String version) {
        this.dataDir = dataDir;
        this.builtinNodes = builtinNodes;
        this.scheduler = scheduler;
        this.params = params;
        this.mailConfig = mailConfig;
        this.kdf = kdf;
        this.poll = poll;
        this.sendRate = sendRate;
        this.version = version;
        byte[] t = new byte[16];
        random.nextBytes(t);
        this.token = HexFormat.of().formatHex(t);
        this.api = new Api(this);
        this.lastActivity = scheduler.now();
        scheduler.schedule(IDLE_CHECK_MS, this::lockWhenIdle);
    }

    // ---- relays and the other privacy settings (M7)

    /** {@code relays}: through relays when enough are known, else directly (default). */
    static final String RELAYS_AUTO = "auto";
    /** {@code relays}: through relays only; nothing is sent while too few are known. */
    static final String RELAYS_ALWAYS = "always";
    /** {@code relays}: directly, as before M7. */
    static final String RELAYS_OFF = "off";
    /** How long a received mail may stay in the DHT before it is deleted, at random up to this (spec 9.8). */
    static final java.time.Duration DELETION_DELAY = java.time.Duration.ofHours(6);

    private volatile String relayMode = RELAYS_AUTO;
    private volatile boolean confirmDelivery;
    private i2p.tegami.dht.RelayedNetwork network;

    /** The network the mail client uses: through this node's relays, as the settings say. */
    private synchronized i2p.tegami.dht.MailNetwork network() {
        if (network == null || network.relays() != node.relays()) {
            network = new i2p.tegami.dht.RelayedNetwork(node.dht(), node.relays(),
                    () -> !RELAYS_OFF.equals(relayMode), () -> RELAYS_AUTO.equals(relayMode));
        }
        return network;
    }

    /** Reads the privacy settings and applies them to the mail client. */
    private synchronized void applyPrivacySettings() {
        try {
            Folders f = folders;
            relayMode = (String) f.setting("relays", RELAYS_AUTO);
            confirmDelivery = Boolean.TRUE.equals(f.setting("confirmDelivery", false));
            if (mail != null) {
                mail.setDeletionDelay(Boolean.FALSE.equals(f.setting("delayDeletions", true))
                        ? java.time.Duration.ZERO : DELETION_DELAY);
            }
        } catch (IOException | RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "cannot read the privacy settings; using the defaults", e);
        }
    }

    Map<String, Object> setPrivacy(Map<String, Object> j) throws IOException {
        Folders f = folders();
        if (j.containsKey("relays")) {
            Object m = j.get("relays");
            if (!RELAYS_AUTO.equals(m) && !RELAYS_ALWAYS.equals(m) && !RELAYS_OFF.equals(m)) {
                throw new ApiException(400, "relays is auto, always or off");
            }
            f.setSetting("relays", m);
        }
        for (String k : new String[] {"delayDeletions", "confirmDelivery"}) {
            if (j.containsKey(k)) {
                if (!(j.get(k) instanceof Boolean b)) {
                    throw new ApiException(400, k + " must be true or false");
                }
                f.setSetting(k, b);
            }
        }
        applyPrivacySettings();
        return settings();
    }

    /** What the screen shows of the relays. */
    synchronized Map<String, Object> relayStatus() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", relayMode);
        m.put("known", node == null ? 0 : node.relays().known());
        m.put("needed", i2p.tegami.dht.Relays.Settings.DEFAULT.needed());
        m.put("inUse", network != null && network.relayed());
        m.put("relaying", node != null && node.dht().relaying());
        return m;
    }

    /**
     * Asks, for mail sent with delivery confirmation, whether the recipient
     * has deleted every fragment, that is, received it (spec 9.8); through
     * relays as the rest. Mail older than the retention is no longer asked about.
     */
    private void checkDeliveries(MailClient m, Folders f) {
        long now = scheduler.now();
        try {
            for (String id : f.sentIds()) {
                Map<String, Object> rec = f.sent(id);
                if (rec == null || !(rec.get("confirmKeys") instanceof List<?> keys) || rec.containsKey("delivered")
                        || !(rec.get("time") instanceof Number t)
                        || now - t.longValue() > i2p.tegami.protocol.Protocol.RETENTION.toMillis()) {
                    continue;
                }
                List<Bytes32> ks = new ArrayList<>();
                List<Bytes32> dvs = new ArrayList<>();
                for (Object k : keys) {
                    ks.add(Bytes32.fromHex((String) k));
                }
                for (Object d : (List<?>) rec.get("confirmDvs")) {
                    dvs.add(Bytes32.fromHex((String) d));
                }
                m.delivered(ks, dvs).thenAccept(ok -> {
                    if (!ok || folders != f) {
                        return;
                    }
                    synchronized (this) {
                        try {
                            Map<String, Object> r = f.sent(id);
                            if (r != null) {
                                r.put("delivered", scheduler.now());
                                f.putSent(id, r);
                            }
                        } catch (IOException e) {
                            LOG.log(System.Logger.Level.WARNING, "cannot record a delivery", e);
                        }
                    }
                });
            }
        } catch (IOException | RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "cannot check deliveries", e);
        }
    }

    // ---- mail programs (spec 11)

    /** Plugin configuration keys of the local SMTP and IMAP ports; 0 turns a server off. */
    static final String SMTP_PORT = "smtp.port";
    static final String IMAP_PORT = "imap.port";

    private i2p.tegami.mailserver.SmtpServer smtp;
    private i2p.tegami.mailserver.ImapServer imap;
    private String tlsFingerprint;
    private String mailServerError;
    private final AppPasswordsHolder appPasswords = new AppPasswordsHolder();

    /** Made lazily, since the data directory is known only once constructed. */
    private final class AppPasswordsHolder {
        private AppPasswords value;

        synchronized AppPasswords get() {
            if (value == null) {
                value = new AppPasswords(mailDir(), random);
            }
            return value;
        }
    }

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
            ownerOnly(dataDir.resolve("tls"));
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
            LOG.log(System.Logger.Level.WARNING, "mail servers: " + mailServerError);
        }
    }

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
        AppPasswords.Opened o;
        synchronized (this) {
            if (closed) {
                return null;
            }
            checkUnlockAllowed();
            o = appPasswords.get().open(password);
            if (o == null || !o.address().equalsIgnoreCase(u)) {
                passwordFailed();
                if (o != null) {
                    java.util.Arrays.fill(o.masterKey(), (byte) 0);
                }
                return null;
            }
            failedUnlocks = 0;
            if (store == null) {
                open(LocalStore.withKey(mailDir(), i2p.tegami.crypto.store.MasterKey.ofBytes(o.masterKey()), random));
            }
            java.util.Arrays.fill(o.masterKey(), (byte) 0);
            lastActivity = scheduler.now();
        }
        try {
            identity(o.address());
        } catch (ApiException e) {
            return null; // the identity was deleted
        }
        return o.address();
    }

    /** A new application password for an identity: {id, identity, label, created, password}. */
    Map<String, Object> createAppPassword(String address, String label) throws IOException {
        Identity id = identity(address);
        Folders f = folders();
        String[] made;
        synchronized (this) {
            byte[] mk = store.masterKeyBytes();
            try {
                made = appPasswords.get().add(mk, id.address().toString());
            } finally {
                java.util.Arrays.fill(mk, (byte) 0);
            }
            Map<String, Object> all = f.appPasswords();
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("identity", id.address().toString());
            meta.put("label", label);
            meta.put("created", scheduler.now());
            all.put(made[0], meta);
            f.setAppPasswords(all);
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
        for (Map.Entry<String, Object> e : folders().appPasswords().entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>((Map<String, Object>) e.getValue());
            m.put("id", e.getKey());
            out.add(m);
        }
        return out;
    }

    void deleteAppPassword(String id) throws IOException {
        Folders f = folders();
        synchronized (this) {
            appPasswords.get().remove(id);
            Map<String, Object> all = f.appPasswords();
            all.remove(id);
            f.setAppPasswords(all);
        }
    }

    // ---- locking when idle, and slowing down password guesses

    /** How often the idle time is looked at. */
    static final long IDLE_CHECK_MS = 60_000;

    /** Default of the auto-lock setting, in minutes; 0 never locks. */
    static final int AUTO_LOCK_DEFAULT_MINUTES = 30;

    private long lastActivity;
    private int autoLockMinutes = AUTO_LOCK_DEFAULT_MINUTES;
    private int failedUnlocks;
    private long unlockAllowedAt;

    /** Something the user did: a request from the screen that was not a background refresh, or a mail program. */
    synchronized void touch() {
        lastActivity = scheduler.now();
    }

    /**
     * Locks the store after {@code autoLockMinutes} without activity, so that
     * a page left open, or a script of another console application, cannot
     * use it for ever after one unlock.
     */
    private void lockWhenIdle() {
        synchronized (this) {
            if (closed) {
                return;
            }
            if (store != null && autoLockMinutes > 0
                    && scheduler.now() - lastActivity >= autoLockMinutes * 60_000L) {
                LOG.log(System.Logger.Level.INFO, "locking the mail store after " + autoLockMinutes
                        + " minutes without activity");
                lock();
            }
        }
        scheduler.schedule(IDLE_CHECK_MS, this::lockWhenIdle);
    }

    /**
     * Refuses a password attempt while the wait after earlier failures is not
     * over: 1 s after the third failure in a row, doubling up to 5 minutes.
     */
    private void checkUnlockAllowed() {
        long wait = unlockAllowedAt - scheduler.now();
        if (wait > 0) {
            throw new ApiException(429, "too many wrong passwords; try again in " + ((wait + 999) / 1000)
                    + " s");
        }
    }

    private void passwordFailed() {
        failedUnlocks++;
        if (failedUnlocks >= 3) {
            long wait = Math.min(300_000L, 1000L << Math.min(20, failedUnlocks - 3));
            unlockAllowedAt = scheduler.now() + wait;
        }
    }

    /** Checks the password of the store without opening it again. */
    synchronized void checkPassword(byte[] password) throws IOException {
        checkUnlockAllowed();
        try {
            LocalStore.open(mailDir(), password, random).close();
        } catch (PasswordIncorrectException e) {
            passwordFailed();
            throw new ApiException(403, "wrong password");
        }
        failedUnlocks = 0;
    }

    /** Makes a file or directory readable by its owner only, where the file system knows owners. */
    static void ownerOnly(Path p) {
        try {
            if (Files.exists(p) && Files.getFileStore(p).supportsFileAttributeView("posix")) {
                Files.setPosixFilePermissions(p, java.nio.file.attribute.PosixFilePermissions.fromString(
                        Files.isDirectory(p) ? "rwx------" : "rw-------"));
            }
        } catch (IOException | UnsupportedOperationException e) {
            LOG.log(System.Logger.Level.DEBUG, "cannot restrict " + p, e);
        }
    }

    private void startLoop(I2cpConfig i2cp) {
        while (true) {
            I2cpTransport t = null;
            try {
                Files.createDirectories(dataDir.resolve("node"));
                ownerOnly(dataDir);
                ownerOnly(dataDir.resolve("node"));
                t = I2cpTransport.create(i2cp, dataDir.resolve("node").resolve("node.key"));
                ownerOnly(dataDir.resolve("node").resolve("node.key"));
                synchronized (this) {
                    if (closed) {
                        t.close();
                        return;
                    }
                    connecting = t;
                }
                try {
                    t.connect(); // close() ends it
                } finally {
                    synchronized (this) {
                        connecting = null;
                    }
                }
                synchronized (this) {
                    if (closed) {
                        t.close();
                        return;
                    }
                }
                startNode(t);
                return;
            } catch (IOException | RuntimeException e) {
                // a session that is up but could not carry a node would stay
                // in the router (and in its list of local tunnels) for good
                if (t != null) {
                    t.close();
                }
                synchronized (this) {
                    if (closed) {
                        return;
                    }
                    LOG.log(System.Logger.Level.WARNING, "cannot start the DHT node; trying again in a minute", e);
                    nodeState = "failed";
                    nodeError = String.valueOf(e.getMessage());
                }
            }
            synchronized (this) {
                long until = System.currentTimeMillis() + RETRY_START_MS;
                try {
                    // close() wakes this up
                    for (long left = RETRY_START_MS; !closed && left > 0; left = until - System.currentTimeMillis()) {
                        wait(left);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private void startNode(Transport t) throws IOException {
        NodeConfig nc = new NodeConfig(I2cpConfig.LOCAL, dataDir.resolve("node"), builtinNodes, 0,
                (int) Math.min(Integer.MAX_VALUE, sendRate / 1024));
        NodeDaemon n = new NodeDaemon(nc, scheduler, t, params);
        n.run();
        synchronized (this) {
            if (!closed) {
                node = n;
                nodeState = "running";
                nodeError = null;
                startMail();
                return;
            }
        }
        // closed while the node started: close() did not see it
        n.close();
    }

    // ---- the web interface's entry point

    /**
     * Handles one API request.
     *
     * @param request {method, path below /api, query string or null, body bytes or null, token header or null}
     * @return {status (Integer), content type, body bytes, download file name or null}
     */
    @Override
    public Object[] apply(Object[] request) {
        return api.handle((String) request[0], (String) request[1], (String) request[2], (byte[]) request[3],
                (String) request[4]);
    }

    String token() {
        return token;
    }

    // ---- status and the local store

    synchronized Map<String, Object> status() {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("version", version);
        Map<String, Object> n = new LinkedHashMap<>();
        n.put("state", nodeState);
        n.put("error", nodeError);
        if (node != null) {
            n.put("destination", node.destination().b32());
            n.put("peers", node.dht().routingTable().size());
        }
        s.put("node", n);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("initialized", initialized());
        m.put("unlocked", store != null);
        m.put("ready", mail != null);
        m.put("checking", !checking.isDone());
        s.put("mail", m);
        s.put("sendRate", sendRate);
        s.put("relays", relayStatus());
        return s;
    }

    private Path mailDir() {
        return dataDir.resolve("mail");
    }

    private boolean initialized() {
        return Files.exists(mailDir().resolve("derivparams"));
    }

    synchronized void setup(byte[] password) throws IOException {
        if (initialized()) {
            throw new ApiException(409, "a store exists already; unlock it");
        }
        if (password.length < 8) {
            throw new ApiException(400, "the password must be at least 8 characters");
        }
        open(LocalStore.create(mailDir(), password, kdf.get(), random));
        ownerOnly(mailDir());
    }

    synchronized void unlock(byte[] password) throws IOException {
        if (!initialized()) {
            throw new ApiException(409, "no store yet; set a password first");
        }
        if (store != null) {
            return;
        }
        checkUnlockAllowed();
        try {
            open(LocalStore.open(mailDir(), password, random));
        } catch (PasswordIncorrectException e) {
            passwordFailed();
            throw new ApiException(403, "wrong password");
        }
        failedUnlocks = 0;
    }

    private void open(LocalStore s) {
        store = s;
        folders = new Folders(s);
        summaries.clear();
        lastActivity = scheduler.now();
        try {
            autoLockMinutes = folders.autoLockMinutes();
        } catch (IOException e) {
            autoLockMinutes = AUTO_LOCK_DEFAULT_MINUTES;
        }
        startMail();
    }

    private void startMail() {
        if (store == null || node == null || mail != null || closed) {
            return;
        }
        try {
            mail = new MailClient(network(), scheduler, store, mailConfig, params, random);
            applyPrivacySettings();
            mail.start(poll);
            MailClient m = mail;
            scheduler.schedule(DELIVERY_CHECK_MS, () -> deliveryRound(m));
        } catch (IOException | MailException e) {
            LOG.log(System.Logger.Level.ERROR, "cannot start the mail client", e);
            mail = null;
        }
    }

    /** Asks about deliveries every hour while {@code m} is the running client. */
    private void deliveryRound(MailClient m) {
        Folders f;
        synchronized (this) {
            if (closed || mail != m || folders == null) {
                return;
            }
            f = folders;
        }
        checkDeliveries(m, f);
        scheduler.schedule(DELIVERY_CHECK_MS, () -> deliveryRound(m));
    }

    synchronized void lock() {
        if (mail != null) {
            mail.close();
            mail = null;
        }
        if (store != null) {
            store.close();
            store = null;
        }
        folders = null;
        summaries.clear();
    }

    Folders folders() {
        synchronized (this) {
            if (folders == null) {
                throw new ApiException(423, "locked");
            }
            return folders;
        }
    }

    MailClient mail() {
        synchronized (this) {
            if (store == null) {
                throw new ApiException(423, "locked");
            }
            if (mail == null) {
                throw new ApiException(503, "not connected to I2P yet");
            }
            return mail;
        }
    }

    // ---- identities

    Identity identity(String address) {
        for (Identity id : mail().identities()) {
            if (id.address().toString().equals(address)) {
                return id;
            }
        }
        throw new ApiException(404, "no such identity");
    }

    Identity createIdentity(String name) {
        MailClient m = mail();
        Identity id = m.createIdentity(name);
        publish(m, id);
        return id;
    }

    /**
     * Publishes the key bundle once the node has peers. A node alone would
     * store the bundle only on itself and count that as published; nobody
     * could find it until the next republication a day later.
     */
    private void publish(MailClient m, Identity id) {
        synchronized (this) {
            if (closed || mail != m) {
                return;
            }
            if (node.dht().routingTable().size() == 0) {
                scheduler.schedule(PUBLISH_WAIT_MS, () -> publish(m, id));
                return;
            }
        }
        m.publishBundle(id).whenComplete((v, e) -> {
            if (e != null) {
                LOG.log(System.Logger.Level.WARNING, "could not publish the key bundle of " + id
                        + "; trying again at the next hourly maintenance", e);
            }
        });
    }

    void republish(String address) {
        publish(mail(), identity(address));
    }

    void renameIdentity(String address, String name) {
        mail().renameIdentity(identity(address), name);
    }

    /**
     * Deletes an identity from this device (see MailClient.deleteIdentity).
     * Refused while mail is being fetched, or a mail from it is being sent;
     * its sent copies stay.
     */
    void deleteIdentity(String address, byte[] password) throws IOException {
        checkPassword(password);
        Identity id = identity(address);
        MailClient m = mail();
        Folders f = folders();
        String prefix = id.address().toString() + "_";
        synchronized (this) {
            if (!checking.isDone()) {
                throw new ApiException(409, "mail is being fetched; try again when it is done");
            }
            for (String sid : inFlight) {
                Map<String, Object> rec = f.sent(sid);
                if (rec != null && id.address().toString().equals(rec.get("from"))) {
                    throw new ApiException(409, "a mail from this identity is still being sent");
                }
            }
            m.deleteIdentity(id);
            summaries.keySet().removeIf(k -> k.startsWith(prefix));
            for (Map<String, Object> p : appPasswords()) {
                if (id.address().toString().equals(p.get("identity"))) {
                    deleteAppPassword((String) p.get("id"));
                }
            }
            f.deleteImapState(id.address().toString());
        }
        for (String k : f.seen()) {
            if (k.startsWith(prefix)) {
                f.setSeen(k, false);
            }
        }
    }

    // ---- received mail

    /** Summaries of the messages of an identity, newest first. */
    List<Map<String, Object>> messages(String address) throws IOException {
        Identity id = identity(address);
        MailClient m = mail();
        java.util.Set<String> seen = folders().seen();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Bytes32 msid : m.messageIds(id)) {
            String key = key(id, msid);
            Map<String, Object> s;
            synchronized (this) {
                s = summaries.get(key);
            }
            if (s == null) {
                ReceivedMessage r = m.message(id, msid);
                if (r == null) {
                    continue;
                }
                Mime.Parsed p;
                try {
                    p = Mime.parse(r.message());
                } catch (RuntimeException e) {
                    // one odd mail must not hide the others
                    LOG.log(System.Logger.Level.WARNING, "cannot read the MIME structure of " + msid, e);
                    p = new Mime.Parsed(null, null, null, "(unreadable)", null, "", List.of());
                }
                s = new LinkedHashMap<>();
                s.put("id", msid.toHex());
                s.put("from", p.from());
                s.put("signer", r.signer() == null ? null : r.signer().toString());
                s.put("subject", p.subject());
                s.put("date", p.date());
                s.put("received", r.received());
                s.put("attachments", p.attachments().size());
                s.put("size", r.message().length);
                synchronized (this) {
                    summaries.put(key, s);
                }
            }
            Map<String, Object> copy = new LinkedHashMap<>(s);
            copy.put("seen", seen.contains(key));
            out.add(copy);
        }
        out.sort((a, b) -> Long.compare((Long) b.get("received"), (Long) a.get("received")));
        return out;
    }

    private static String key(Identity id, Bytes32 msid) {
        return id.address().toString() + "_" + msid.toHex();
    }

    ReceivedMessage message(String address, String msid) throws IOException {
        ReceivedMessage r = mail().message(identity(address), parseId(msid));
        if (r == null) {
            throw new ApiException(404, "no such message");
        }
        return r;
    }

    void setSeen(String address, String msid, boolean seen) throws IOException {
        Identity id = identity(address);
        folders().setSeen(key(id, parseId(msid)), seen);
    }

    void deleteMessage(String address, String msid) throws IOException {
        Identity id = identity(address);
        Bytes32 m = parseId(msid);
        mail().deleteMessage(id, m);
        folders().setSeen(key(id, m), false);
        synchronized (this) {
            summaries.remove(key(id, m));
        }
    }

    /**
     * Reads every mailbox of every identity now, in the background, unless a
     * check started here is still running: a long mail takes a while to fetch,
     * and a second poll would fetch the same packets again.
     */
    void check() {
        MailClient m = mail();
        synchronized (this) {
            if (!checking.isDone()) {
                return;
            }
            List<java.util.concurrent.CompletableFuture<?>> fs = new ArrayList<>();
            for (Identity id : m.identities()) {
                fs.add(m.poll(id).whenComplete((r, e) -> {
                    if (e != null) {
                        LOG.log(System.Logger.Level.INFO, "polling " + id + " failed", e);
                    }
                }));
            }
            checking = java.util.concurrent.CompletableFuture.allOf(
                    fs.toArray(new java.util.concurrent.CompletableFuture<?>[0]));
        }
        checkDeliveries(m, folders());
    }

    synchronized boolean checking() {
        return !checking.isDone();
    }

    private static Bytes32 parseId(String hex) {
        try {
            return Bytes32.fromHex(hex);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new ApiException(400, "bad message id");
        }
    }

    // ---- sending

    /**
     * Sends a mail in the background and records it under sent/.
     *
     * @param fromAddress an identity, or {@code null} for anonymous mail
     * @return the ID of the sent record
     */
    String send(String fromAddress, String to, String subject, String text, List<Mime.Attachment> attachments,
            boolean signed) throws IOException {
        Identity from = fromAddress == null ? null : identity(fromAddress);
        Address rcpt;
        try {
            rcpt = Address.parseMailAddress(to);
        } catch (i2p.tegami.crypto.InvalidAddressException e) {
            throw new ApiException(400, "bad address: " + e.getMessage());
        }
        if (signed && from == null) {
            throw new ApiException(400, "anonymous mail cannot be signed");
        }
        byte[] message = Mime.compose(from == null ? null : from.name(),
                from == null ? null : from.address() + "@" + Address.MAIL_DOMAIN,
                rcpt + "@" + Address.MAIL_DOMAIN, subject, text, attachments, scheduler.now(), random);
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("from", from == null ? null : from.address().toString());
        rec.put("to", rcpt.toString());
        rec.put("subject", subject);
        rec.put("signed", signed);
        rec.put("message", Base64.getEncoder().encodeToString(message));
        byte[] idb = new byte[16];
        random.nextBytes(idb);
        String id = HexFormat.of().formatHex(idb);
        return dispatch(id, from, rcpt, message, signed, rec);
    }

    /**
     * Sends a message a mail program gave over SMTP to one recipient, and
     * records it under sent/ as mail sent from the screen is.
     *
     * @param fromAddress the identity, or {@code null} for anonymous mail sent through {@code via}
     */
    String sendMessage(String fromAddress, String to, byte[] message, String subject, boolean signed)
            throws IOException {
        return sendMessage(fromAddress, null, to, message, subject, signed);
    }

    String sendMessage(String fromAddress, String via, String to, byte[] message, String subject, boolean signed)
            throws IOException {
        Identity from = fromAddress == null ? null : identity(fromAddress);
        Address rcpt;
        try {
            rcpt = Address.parseMailAddress(to);
        } catch (i2p.tegami.crypto.InvalidAddressException e) {
            throw new ApiException(400, "bad address: " + e.getMessage());
        }
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("from", from == null ? null : from.address().toString());
        if (via != null) {
            rec.put("via", via);
        }
        rec.put("to", rcpt.toString());
        rec.put("subject", subject);
        rec.put("signed", signed);
        rec.put("message", Base64.getEncoder().encodeToString(message));
        byte[] idb = new byte[16];
        random.nextBytes(idb);
        return dispatch(HexFormat.of().formatHex(idb), from, rcpt, message, signed && from != null, rec);
    }

    /** Sends a recorded mail again. */
    String retry(String id) throws IOException {
        Map<String, Object> rec = folders().sent(id);
        if (rec == null) {
            throw new ApiException(404, "no such sent mail");
        }
        if ("sending".equals(rec.get("status"))) {
            throw new ApiException(409, "still sending");
        }
        String fromAddress = (String) rec.get("from");
        Identity from = fromAddress == null ? null : identity(fromAddress);
        Address rcpt;
        try {
            rcpt = Address.parse((String) rec.get("to"));
        } catch (i2p.tegami.crypto.InvalidAddressException e) {
            throw new IOException("bad record", e);
        }
        if (!(rec.get("message") instanceof String b64)) {
            throw new ApiException(409, "the content of this mail was not kept");
        }
        byte[] message = Base64.getDecoder().decode(b64);
        return dispatch(id, from, rcpt, message, Boolean.TRUE.equals(rec.get("signed")), rec);
    }

    private String dispatch(String id, Identity from, Address rcpt, byte[] message, boolean signed,
            Map<String, Object> rec) throws IOException {
        MailClient m = mail();
        Folders f = folders();
        java.util.concurrent.CompletableFuture<MailClient.SendResult> sending;
        synchronized (this) {
            sending = m.send(from, rcpt, message, signed);
            if (sending.isCompletedExceptionally()) {
                refuseAtOnce(sending);
            }
            rec.put("time", scheduler.now());
            rec.put("status", "sending");
            rec.remove("error");
            f.putSent(id, rec);
            inFlight.add(id);
        }
        sending.whenComplete((r, e) -> {
            synchronized (this) {
                // the record is written before the send stops counting as in flight: sent() must
                // never see it "sending" and not in flight, or it would take it for interrupted
                try {
                    finished(id, rec, f, r, e);
                } finally {
                    inFlight.remove(id);
                }
            }
        });
        return id;
    }

    /**
     * A send that failed before it started because the message does not fit
     * its mailbox: an error for the request, no sent record.
     */
    private void refuseAtOnce(java.util.concurrent.CompletableFuture<MailClient.SendResult> sending) {
        Throwable c;
        try {
            sending.join();
            return;
        } catch (java.util.concurrent.CompletionException e) {
            c = e.getCause() == null ? e : e.getCause();
        }
        if (c instanceof MessageTooLargeException t) {
            if (t.allowed() == params.pubMaxFragments()) {
                throw new ApiException(413, "Too large for a first mail to this address (" + t.needed()
                        + " fragments, at most " + t.allowed() + ", about " + approxKib(t.allowed())
                        + " KiB). Once they have written to you with a signed mail, you can send up to "
                        + approxMib(params.maxFragments()) + " MiB.");
            }
            throw new ApiException(413, "Too large: " + t.needed() + " fragments, at most " + t.allowed()
                    + " (attachments up to about " + approxMib(t.allowed()) + " MiB).");
        }
        // anything else (no key bundle yet, say) is recorded as a failed send that can be retried
    }

    /**
     * About how much of an already compressed attachment fits in
     * {@code fragments}. Base64 adds a third and Deflate takes most of it
     * back: the 18 MiB Measure run carried 6.5 KiB of attachment in each
     * 6,970-byte fragment, about 95 %; this says 90 %.
     */
    private long approxKib(int fragments) {
        return (long) fragments * params.fragmentSize() * 9 / 10 / 1024;
    }

    private long approxMib(int fragments) {
        return approxKib(fragments) / 1024;
    }

    /** Records the outcome of a send; called under the engine's lock. */
    private void finished(String id, Map<String, Object> rec, Folders f, MailClient.SendResult r, Throwable e) {
        if (folders != f) {
            return; // locked meanwhile; the record stays "sending" and is fixed at the next unlock
        }
        rec.put("status", e == null ? "sent" : "failed");
        if (e != null) {
            Throwable c = e instanceof java.util.concurrent.CompletionException && e.getCause() != null
                    ? e.getCause() : e;
            LOG.log(System.Logger.Level.WARNING, "sending " + id + " failed: " + c.getMessage());
            rec.put("error", c.getMessage());
        } else {
            rec.put("fragments", r.fragments());
            rec.put("privateMailbox", r.privateMailbox());
            if (confirmDelivery && !r.keys().isEmpty()) {
                // what the sender needs to ask for deletion records later (spec 9.8)
                rec.put("confirmKeys", r.keys().stream().map(Bytes32::toHex).toList());
                rec.put("confirmDvs", r.dvs().stream().map(Bytes32::toHex).toList());
            }
            dropContentUnlessKept(rec, f);
        }
        try {
            f.putSent(id, rec);
        } catch (IOException ex) {
            LOG.log(System.Logger.Level.WARNING, "cannot update sent mail " + id, ex);
        }
    }

    /** Removes the content of a sent mail if the settings say not to keep it; keeps it if they cannot be read. */
    private static void dropContentUnlessKept(Map<String, Object> rec, Folders f) {
        try {
            if (!f.keepSentContent()) {
                rec.remove("message");
            }
        } catch (IOException ex) {
            LOG.log(System.Logger.Level.WARNING, "cannot read the settings", ex);
        }
    }

    Map<String, Object> settings() throws IOException {
        Folders f = folders();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("keepSentContent", f.keepSentContent());
        m.put("autoLockMinutes", f.autoLockMinutes());
        m.put("relays", f.setting("relays", RELAYS_AUTO));
        m.put("delayDeletions", f.setting("delayDeletions", true));
        m.put("confirmDelivery", f.setting("confirmDelivery", false));
        return m;
    }

    /**
     * Changes whether the content of sent mail is kept; with {@code forgetOld},
     * also removes it from mail already sent (not from mail still to be sent
     * or failed, which may be sent again).
     */
    Map<String, Object> setKeepSentContent(boolean keep, boolean forgetOld) throws IOException {
        Folders f = folders();
        synchronized (this) {
            f.setKeepSentContent(keep);
            if (!keep && forgetOld) {
                for (String id : f.sentIds()) {
                    Map<String, Object> rec = f.sent(id);
                    if (rec != null && "sent".equals(rec.get("status")) && rec.remove("message") != null) {
                        f.putSent(id, rec);
                    }
                }
            }
        }
        return settings();
    }

    /** Sets the auto-lock time: 0 (never) or 5 to 1440 minutes. */
    Map<String, Object> setAutoLockMinutes(int minutes) throws IOException {
        if (minutes != 0 && (minutes < 5 || minutes > 1440)) {
            throw new ApiException(400, "autoLockMinutes is 0 or 5 to 1440");
        }
        Folders f = folders();
        synchronized (this) {
            f.setAutoLockMinutes(minutes);
            autoLockMinutes = minutes;
        }
        return settings();
    }

    /** Sent mail, newest first, without the message bytes. Records left "sending" by a stop become "failed". */
    List<Map<String, Object>> sent() throws IOException {
        Folders f = folders();
        List<Map<String, Object>> out = new ArrayList<>();
        for (String id : f.sentIds()) {
            Map<String, Object> rec;
            synchronized (this) { // see dispatch: a send that finishes writes its record under this lock
                rec = f.sent(id);
                if (rec == null) {
                    continue;
                }
                if ("sending".equals(rec.get("status")) && !inFlight(id)) {
                    rec.put("status", "failed");
                    rec.put("error", "interrupted");
                    f.putSent(id, rec);
                }
            }
            Map<String, Object> s = new LinkedHashMap<>(rec);
            s.put("kept", s.remove("message") != null);
            s.put("id", id);
            out.add(s);
        }
        out.sort((a, b) -> Long.compare(((Number) b.get("time")).longValue(), ((Number) a.get("time")).longValue()));
        return out;
    }

    private boolean inFlight(String id) {
        return inFlight.contains(id);
    }

    @Override
    public void close() {
        NodeDaemon n;
        I2cpTransport c;
        Thread s;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            LOG.log(System.Logger.Level.INFO, "stopping the engine");
            for (java.io.Closeable server : new java.io.Closeable[] {smtp, imap}) {
                if (server != null) {
                    try {
                        server.close();
                    } catch (IOException e) {
                        LOG.log(System.Logger.Level.DEBUG, "closing a mail server", e);
                    }
                }
            }
            try {
                lock();
            } catch (RuntimeException | LinkageError e) {
                // the node below must be closed whatever happens here
                LOG.log(System.Logger.Level.WARNING, "error closing the mail store", e);
            }
            n = node;
            node = null;
            c = connecting;
            s = starter;
            notifyAll(); // a start thread waiting to try again
        }
        if (c != null) {
            c.close(); // ends a connect in progress
        }
        if (n != null) {
            n.close(); // closes the transport, and the scheduler if it is a real one
        } else if (scheduler instanceof RealScheduler r) {
            r.close();
        }
        // the plugin closes our class loader next; let the start thread finish first
        if (s != null && s != Thread.currentThread()) {
            try {
                s.join(STOP_WAIT_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        LOG.log(System.Logger.Level.INFO, "engine stopped" + (n != null ? ", I2CP session closed" : ""));
    }
}
