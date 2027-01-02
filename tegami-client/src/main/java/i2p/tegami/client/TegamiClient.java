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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import i2p.tegami.client.ClientException.Reason;
import i2p.tegami.client.MessageSummary.Place;
import i2p.tegami.core.Backup;
import i2p.tegami.core.HeaderFilter;
import i2p.tegami.core.Identity;
import i2p.tegami.core.LocalStore;
import i2p.tegami.core.MailClient;
import i2p.tegami.core.MailConfig;
import i2p.tegami.core.MailException;
import i2p.tegami.core.MessageTooLargeException;
import i2p.tegami.core.Randoms;
import i2p.tegami.core.ReceivedMessage;
import i2p.tegami.core.Sending;
import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.InvalidAddressException;
import i2p.tegami.crypto.OldAddressException;
import i2p.tegami.crypto.ReserveCopy;
import i2p.tegami.crypto.PrivateFile;
import i2p.tegami.crypto.store.BackupException;
import i2p.tegami.crypto.store.MasterKey;
import i2p.tegami.crypto.store.PasswordIncorrectException;
import i2p.tegami.dht.MailNetwork;
import i2p.tegami.dht.Node;
import i2p.tegami.dht.RelayedNetwork;
import i2p.tegami.dht.Relays;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.transport.Futures;
import i2p.tegami.transport.RealScheduler;
import i2p.tegami.transport.Scheduler;
import i2p.tegami.transport.Transport;
import i2p.tegami.transport.i2cp.I2cpConfig;
import i2p.tegami.transport.i2cp.I2cpTransport;

/**
 * A Tegami client without a screen: a DHT node and, once the local store is
 * open, a mail client on it. The plugin and the Android app are screens on
 * top of this. Saved mail, identities, contacts and settings are there
 * whether the node runs or not; sending and {@link #check} need it.
 *
 * <p>Every method may be called from any thread. Those that read or write the
 * store take a while, {@link #setup} and {@link #unlock} up to seconds
 * (Argon2id): call them from a background thread. What the user can do
 * something about is thrown as a {@link ClientException}.
 */
public final class TegamiClient implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(TegamiClient.class.getName());

    /** How often to ask whether sent mail was delivered, if that is turned on. */
    private static final long DELIVERY_CHECK_MS = 3_600_000;
    /**
     * Copies for those under Bcc go out at random times within this of the
     * mail: storage nodes that saw them arrive together with the others could
     * tell whom the sender did not name.
     */
    static final long BCC_SPREAD_MS = 15 * 60_000;
    /** The same for {@link #tell}. */
    static final long TELL_SPREAD_MS = 24 * 3_600_000L;
    /** A timer that comes later than this was held up by more than a busy computer. */
    private static final long SLEPT_MS = 30_000;
    /** How many copies of a mail are sent at once, unless it is larger than {@link #LARGE}. */
    private static final int COPIES_AT_ONCE = 3;
    /** From this size on, one copy after the other: each is in memory while it is sent. */
    private static final int LARGE = 1 << 20;
    /** The most messages named in a References header. */
    private static final int MAX_REFERENCES = 20;
    private static final String BLOCKED = "blocked";
    private static final String NO_ANONYMOUS = "noAnonymous";
    private static final String NEW_ADDRESSES_SEEN = "newAddressesSeen";
    private static final String RESERVE_HINT_SEEN = "reserveHintSeen";
    /**
     * An address is this old before the user is told to write down its reserve
     * key: first things first. A day of it may only be said ({@code FROM} of the first key).
     */
    static final long RESERVE_HINT_AFTER_MS = 2 * 86_400_000L;
    /** Answers each signed mail by itself, for those who have nobody to write to yet; its operator can read what it gets. */
    public static final String TEST_ADDRESS = "tg1ak6eupqhan54ayjgefyfar7fapzplv7docsai7zuzckph4hcbhq5bcmgtrfa";
    /** The store was given up for its backup: nothing is fetched or sent. */
    private static final String MOVED_AWAY = "movedAway";
    /** The store was restored, and its identities need new encryption keys before anything else. */
    private static final String RENEW_KEYS = "renewKeys";
    /** Those that still wait for theirs: address → when. */
    private static final String RENEW_LATER = "renewLater";
    /** So far apart the addresses of a restored store get their new keys: the bundles say when, and everybody can read them. */
    static final long RENEW_APART_LEAST_MS = 20 * 60_000L;
    static final long RENEW_APART_MOST_MS = 60 * 60_000L;
    private static final Pattern MESSAGE_ID = Pattern.compile("<[!-;=?-~]{1,200}>");
    static final long RETRY_START_MS = 60_000;
    /** How often to look for peers before the upkeep starts. */
    static final long PEERS_WAIT_MS = 5_000;
    /** How often to look for peers before publishing a new identity's bundle. */
    static final long PUBLISH_WAIT_MS = 30_000;
    /** How long close() waits for the start thread, so that a plugin's class loader outlives it. */
    static final long STOP_WAIT_MS = 10_000;
    /** How often the idle time is looked at. */
    static final long IDLE_CHECK_MS = 60_000;
    /** From connecting to the router again to looking for mail, for which the node has to find the others first. */
    static final long CHECK_AGAIN_MS = 15_000;
    /** Default of the auto-lock setting, in minutes; 0 never locks. */
    public static final int AUTO_LOCK_DEFAULT_MINUTES = 30;
    /** How long a received mail may stay in the DHT before it is deleted, at random up to this (spec 9.8). */
    static final Duration DELETION_DELAY = Duration.ofHours(6);

    /** The work asked of strangers unless the user wants more, in bits. */
    public static final int USUAL_WORK = MailConfig.DEFAULT.bundlePow();
    /** The most that senders do. */
    public static final int MOST_WORK = MailClient.MAX_POW;

    private final ClientConfig config;
    private final Path dataDir;
    private final Scheduler scheduler;
    private final SecureRandom random = new SecureRandom();

    private Node node;
    private Status.NodeState nodeState = Status.NodeState.STARTING;
    private String nodeError;
    private RelayedNetwork network;
    private LocalStore store;
    /** The store is open and mail is fetched, but nothing of it is shown; see {@link #lockScreen}. */
    private boolean screenLocked;
    private Folders folders;
    private MailClient mail;
    /** What {@link #messages} read before; {@code seen} is not kept here. */
    private final Map<String, MessageSummary> summaries = new HashMap<>();
    /** The last {@link #check}. */
    private CompletableFuture<Void> checking = CompletableFuture.completedFuture(null);
    private boolean checkIncomplete;
    /** Sent mail of which copies are being sent or wait for it, by ID. */
    private final Map<String, Outgoing> outgoing = new HashMap<>();
    /** Copies that were being sent when the store was locked, by the ID of the mail; see {@link #lock}. */
    private final Map<String, Unattended> unattended = new HashMap<>();
    /** The copies that are being sent, also while the store is locked, by {@link #copy}. */
    private final Map<String, Sending> sendings = new HashMap<>();
    private volatile RelayMode relayMode = RelayMode.AUTO;
    private volatile boolean confirmDelivery;
    /** What {@link #unwanted} goes by; the mail client asks under its own lock, so this is replaced, not changed. */
    private volatile Set<String> blocked = Set.of();
    private volatile Set<String> noAnonymous = Set.of();
    private boolean movedAway;
    private boolean restoring;
    private long lastActivity;
    private int autoLockMinutes = AUTO_LOCK_DEFAULT_MINUTES;
    private int failedUnlocks;
    private long unlockAllowedAt;
    private boolean closed;
    /** The session being connected by the start thread, so that close() can end the attempt. */
    private I2cpTransport connecting;
    private Thread starter;
    /** Ends the wait before the next attempt to connect. */
    private boolean connectNow;

    /** A client with its node not started yet; see {@link #connect}. */
    public TegamiClient(ClientConfig config) {
        this(config, new RealScheduler(4));
    }

    /** On a scheduler of the caller's; {@link #close} closes it if it is a {@link RealScheduler}. */
    public TegamiClient(ClientConfig config, Scheduler scheduler) {
        this.config = config;
        this.dataDir = config.dataDir();
        this.scheduler = scheduler;
        this.lastActivity = scheduler.now();
        try {
            LocalStore.recover(mailDir());
        } catch (IOException e) {
            LOG.log(Level.SEVERE, "cannot finish the last change of the password", e);
        }
        scheduler.schedule(IDLE_CHECK_MS, this::lockWhenIdle);
    }

    // ---- the node

    /**
     * Connects to the router and starts the node, in the background; while
     * that fails, it is tried again every minute, and so it is when the
     * router goes away later. Call it once.
     */
    public void connect(I2cpConfig i2cp) {
        Thread t = new Thread(() -> startLoop(i2cp), "Tegami start");
        t.setDaemon(true);
        synchronized (this) {
            if (starter != null || node != null || closed) {
                throw new IllegalStateException("connected before, or closed");
            }
            starter = t;
        }
        t.start();
    }

    private void startLoop(I2cpConfig i2cp) {
        while (true) {
            I2cpTransport t = null;
            try {
                Files.createDirectories(dataDir.resolve("node"));
                PrivateFile.restrict(dataDir);
                PrivateFile.restrict(dataDir.resolve("node"));
                t = I2cpTransport.create(i2cp, dataDir.resolve("node").resolve("node.key"));
                PrivateFile.restrict(dataDir.resolve("node").resolve("node.key"));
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
                    LOG.log(Level.WARNING, "cannot start the DHT node; trying again in a minute", e);
                    nodeState = Status.NodeState.FAILED;
                    nodeError = String.valueOf(e.getMessage());
                }
            }
            synchronized (this) {
                long until = System.currentTimeMillis() + RETRY_START_MS;
                try {
                    // close() wakes this up
                    for (long left = RETRY_START_MS; !closed && !connectNow && left > 0; left = until - System.currentTimeMillis()) {
                        wait(left);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                connectNow = false;
            }
        }
    }

    /** Tries to connect again at once, if the last attempt failed: the user has just started the router, say. */
    public synchronized void connectNow() {
        if (node != null) {
            node.transport().reconnectNow();
        } else if (nodeState == Status.NodeState.FAILED) {
            nodeState = Status.NodeState.STARTING;
            connectNow = true;
            notifyAll();
        }
    }

    /** Starts the node on a transport that is open already, such as one of the simulated network. */
    public void startNode(Transport t) throws IOException {
        Node n = new Node(dataDir.resolve("node"), config.builtinNodes(), config.sendRate(), scheduler, t,
                config.params());
        n.run();
        t.onReconnect(this::connectedAgain);
        synchronized (this) {
            if (!closed) {
                node = n;
                nodeState = Status.NodeState.RUNNING;
                nodeError = null;
                startUpkeep();
                return;
            }
        }
        // closed while the node started: close() did not see it
        n.close();
    }

    /** Goes on with what waited for the router, and looks for the mail that came meanwhile. */
    private void connectedAgain() {
        synchronized (this) {
            if (closed) {
                return;
            }
            for (Outgoing o : List.copyOf(outgoing.values())) {
                scheduleOverdue(o.rec);
                pump(o);
            }
        }
        scheduler.schedule(CHECK_AGAIN_MS, () -> {
            try {
                synchronized (this) {
                    if (closed || mail == null) {
                        return;
                    }
                }
                check();
            } catch (ClientException e) {
                LOG.log(Level.FINE, "locked or disconnected again", e);
            }
        });
    }

    private boolean isConnected() {
        return node != null && node.connected();
    }

    /** The network the mail client uses: through this node's relays, as the settings say; {@code null} before it runs. */
    private synchronized MailNetwork network() {
        if (node == null) {
            return null;
        }
        if (network == null || network.relays() != node.relays()) {
            network = new RelayedNetwork(node.dht(), node.relays(),
                    () -> relayMode != RelayMode.OFF, () -> relayMode == RelayMode.AUTO);
        }
        return network;
    }

    /** What a screen shows of the client. */
    public synchronized Status status() {
        lockIfIdle();
        Status.NodeState nodeState = this.nodeState;
        String nodeError = this.nodeError;
        if (node != null) {
            nodeState = switch (node.transport().connection()) {
                case UP -> Status.NodeState.RUNNING;
                case CONNECTING -> Status.NodeState.STARTING;
                case DOWN -> Status.NodeState.FAILED;
            };
            nodeError = node.transport().connectionProblem();
        }
        return new Status(nodeState, nodeError, node == null ? null : node.destination().b32(),
                node == null ? 0 : node.dht().routingTable().size(), initialized(), store != null && !screenLocked,
                store != null && screenLocked, mail != null && nodeState == Status.NodeState.RUNNING && !screenLocked, hasPassword(),
                !checking.isDone(), checkIncomplete, new Status.RelayStatus(relayMode, node == null ? 0 : node.relays().known(),
                        Relays.Settings.DEFAULT.needed(), node != null && relayMode != RelayMode.OFF && node.relays().ready(),
                        node != null && node.dht().relaying()), movedAway);
    }

    // ---- the local store

    /** The directory of the encrypted store. */
    public Path mailDir() {
        return dataDir.resolve("mail");
    }

    private boolean initialized() {
        return hasPassword() || Files.exists(mailDir().resolve("state"));
    }

    private boolean hasPassword() {
        return Files.exists(mailDir().resolve("derivparams"));
    }

    /** Creates the store with a password. */
    public synchronized void setup(byte[] password) throws IOException {
        checkNoStore();
        checkLength(password);
        open(LocalStore.create(mailDir(), password, config.kdf().get(), random));
        PrivateFile.restrict(mailDir());
    }

    private static void checkLength(byte[] password) {
        if (password.length < 8) {
            throw new ClientException(Reason.PASSWORD_TOO_SHORT, "the password must be at least 8 characters");
        }
    }

    /**
     * Gives the open store another password, or its first one. The whole
     * store is encrypted anew, which takes a while with much mail; mail goes
     * on afterwards as before. The application passwords of the plugin open
     * nothing any more, nor does a key kept elsewhere.
     *
     * @param old the password until now; anything if there is none
     */
    public synchronized void changePassword(byte[] old, byte[] password) throws IOException {
        checkLength(password);
        LocalStore s = openStore();
        checkPassword(old);
        s.changePassword(password, config.kdf().get());
    }

    /**
     * Takes the password away: from now on {@code masterKey} opens the store,
     * which the caller has already put where the platform keeps keys, as
     * with {@link #setupWithKey}. As {@link #changePassword} otherwise.
     *
     * @param old       the password until now; anything if there is none
     * @param masterKey {@value MasterKey#SIZE} random bytes; the caller wipes them
     */
    public synchronized void removePassword(byte[] old, byte[] masterKey) throws IOException {
        LocalStore s = openStore();
        checkPassword(old);
        s.changeKey(MasterKey.ofBytes(masterKey));
    }

    private LocalStore openStore() {
        if (store == null || screenLocked) {
            throw new ClientException(Reason.LOCKED, "locked");
        }
        return store;
    }

    /**
     * Creates the store without a password. The caller keeps the key where
     * the platform keeps keys, such as the Android Keystore, and opens the
     * store with {@link #unlockWithKey}.
     *
     * @param masterKey {@value MasterKey#SIZE} random bytes; the caller wipes them
     */
    public synchronized void setupWithKey(byte[] masterKey) throws IOException {
        checkNoStore();
        open(LocalStore.withKey(mailDir(), MasterKey.ofBytes(masterKey), random));
        PrivateFile.restrict(mailDir());
    }

    /** Opens the store, and the screen if that is locked; nothing happens if both are open. */
    public synchronized void unlock(byte[] password) throws IOException {
        if (!hasPassword()) {
            throw new ClientException(Reason.NOT_SET_UP, "no store with a password yet");
        }
        if (store != null) {
            if (screenLocked) {
                checkPassword(password);
                unlockScreen();
            }
            return;
        }
        checkUnlockAllowed();
        try {
            open(LocalStore.open(mailDir(), password, random));
        } catch (PasswordIncorrectException e) {
            passwordFailed();
            throw new ClientException(Reason.WRONG_PASSWORD, "wrong password");
        }
        failedUnlocks = 0;
    }

    /** Where the master key comes from when no password is typed; see {@link #unlockWithKey}. */
    @FunctionalInterface
    public interface KeySource {
        /** The master key, or {@code null} if what the user gave does not open it. The caller wipes it. */
        byte[] masterKey() throws IOException;
    }

    /**
     * Opens the store with a master key kept elsewhere: under an application
     * password, say. A source that gives none counts as a wrong password.
     *
     * @return false if the source gave none, or the client is closed
     */
    public synchronized boolean unlockWithKey(KeySource source) throws IOException {
        if (closed) {
            return false;
        }
        if (!initialized()) {
            throw new ClientException(Reason.NOT_SET_UP, "no store yet");
        }
        checkUnlockAllowed();
        byte[] mk = source.masterKey();
        if (mk == null) {
            passwordFailed();
            return false;
        }
        try {
            if (store == null) {
                open(LocalStore.withKey(mailDir(), MasterKey.ofBytes(mk), random));
            } else if (!isMasterKey(mk)) {
                passwordFailed();
                return false;
            }
        } finally {
            Arrays.fill(mk, (byte) 0);
        }
        failedUnlocks = 0;
        unlockScreen();
        return true;
    }

    private boolean isMasterKey(byte[] mk) {
        byte[] own = store.masterKeyBytes();
        try {
            return Bytes.constantTimeEquals(own, mk);
        } finally {
            Arrays.fill(own, (byte) 0);
        }
    }

    private void unlockScreen() {
        screenLocked = false;
        lastActivity = scheduler.now();
    }

    /**
     * Shows nothing of the store until it is unlocked again, but goes on
     * fetching and sending mail: the key stays in memory. Only
     * {@link #status}, {@link #check} and {@link #unseen} answer meanwhile.
     * {@link #lock} closes the store altogether.
     */
    public synchronized void lockScreen() {
        if (store != null) {
            screenLocked = true;
            summaries.clear();
        }
    }

    /** The master key of the open store, to keep it elsewhere. The caller wipes it. */
    public synchronized byte[] masterKey() {
        return openStore().masterKeyBytes();
    }

    private void open(LocalStore s) {
        store = s;
        screenLocked = false;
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

    /**
     * The trash as it was until 0.4.0, when only mail programs had one: in the
     * document that the engine keeps for them. A mail could be in the inbox as
     * well then, if a program had copied it to the trash and not yet removed it.
     */
    private Map<String, Place> oldTrash() throws IOException {
        Map<String, Place> out = new LinkedHashMap<>();
        for (Identity id : mail.identities()) {
            for (Address a : new Address[] {id.address(), id.oldAddress()}) {
                if (a != null && folders.document("imap_" + a) instanceof Map<?, ?> d && d.get("trash") instanceof List<?> l) {
                    l.forEach(msid -> out.put(id.address() + "_" + msid, Place.TRASH));
                }
            }
        }
        return out;
    }

    /** The mail client reads saved mail without the node; the rest waits for {@link #startUpkeep}. */
    private void startMail() {
        if (store == null || mail != null || closed) {
            return;
        }
        try {
            mail = new MailClient(new LateNetwork(this::network), scheduler, store, config.mail(), config.params(), random);
            Map<String, String> moved = new java.util.HashMap<>();
            for (Identity id : mail.identities()) {
                if (id.oldAddress() != null) {
                    moved.put(id.oldAddress().toString(), id.address().toString());
                }
            }
            folders.setMoved(moved);
            if (folders.places() == null) {
                folders.setPlaces(oldTrash());
            }
            takeBack();
            applyPrivacySettings();
            mail.setUnwanted(this::unwanted);
            readUnwanted();
            if (Boolean.TRUE.equals(folders.setting(RENEW_KEYS, false))) {
                renewAll();
                folders.setSetting(RENEW_KEYS, false);
            } else {
                renewWaiting();
            }
            movedAway = Boolean.TRUE.equals(folders.setting(MOVED_AWAY, false));
            startUpkeep();
        } catch (IOException | MailException e) {
            LOG.log(Level.SEVERE, "cannot start the mail client", e);
            mail = null;
        }
    }

    /**
     * Sees to it that every address gets a new encryption key, one now and the
     * others later on. Until then mail to those may be sealed to a key that is
     * lost; but made together, the keys would show that the addresses
     * belong to one person. Called under this object's lock.
     */
    private void renewAll() throws IOException {
        Map<String, Object> waiting = new LinkedHashMap<>();
        mail.identities().forEach(id -> waiting.put(id.address().toString(), 0L));
        folders.setSetting(RENEW_LATER, waiting);
        renewWaiting();
    }

    /**
     * Renews the key of one of those that are due, whichever, and gives the
     * others that are due new times. Called under this object's lock.
     */
    private void renewWaiting() throws IOException {
        if (!(folders.setting(RENEW_LATER, null) instanceof Map<?, ?> kept) || kept.isEmpty()
                || Boolean.TRUE.equals(folders.setting(MOVED_AWAY, false))) {
            return;
        }
        long now = scheduler.now();
        List<Identity> due = new ArrayList<>();
        Map<String, Object> waiting = new LinkedHashMap<>();
        for (Identity id : mail.identities()) { // one that was deleted meanwhile is forgotten
            Object when = kept.get(id.address().toString());
            if (when instanceof Number n && n.longValue() > now) {
                waiting.put(id.address().toString(), n.longValue());
            } else if (when != null) {
                due.add(id);
            }
        }
        java.util.Collections.shuffle(due, random);
        long time = now;
        for (Identity id : due.subList(Math.min(1, due.size()), due.size())) {
            time += Randoms.between(random, RENEW_APART_LEAST_MS, RENEW_APART_MOST_MS);
            waiting.put(id.address().toString(), time);
        }
        if (!due.isEmpty()) {
            mail.renewKey(due.get(0));
            publish(mail, due.get(0));
        }
        folders.setSetting(RENEW_LATER, waiting);
        MailClient m = mail;
        waiting.values().stream().mapToLong(v -> ((Number) v).longValue()).min().ifPresent(next ->
                scheduler.schedule(next - now, () -> {
                    synchronized (this) {
                        if (!closed && mail == m) {
                            try {
                                renewWaiting();
                            } catch (IOException e) {
                                LOG.log(Level.WARNING, "cannot renew a key; trying again when the store is opened", e);
                            }
                        }
                    }
                }));
    }

    /**
     * Starts polling, key rotation and asking about deliveries, once there are
     * a mail client and a node that knows others. Rotation publishes key
     * bundles that are due, and a node alone would store them only on itself
     * and count that as published: nobody could write to the identity until
     * the next day (see {@link #publish}).
     */
    private void startUpkeep() {
        MailClient m = mail;
        if (m == null || node == null || movedAway) {
            return;
        }
        if (node.dht().routingTable().size() == 0) {
            scheduler.schedule(PEERS_WAIT_MS, () -> {
                synchronized (this) {
                    if (!closed && mail == m) {
                        startUpkeep();
                    }
                }
            });
            return;
        }
        m.start(config.poll());
        resumeOutbox();
        scheduler.schedule(DELIVERY_CHECK_MS, () -> deliveryRound(m));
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

    /**
     * Closes the store: no mail is fetched until it is opened again, and the
     * keys are gone from memory. Copies that are being sent go on, since they
     * were encrypted at the start and need nothing of the store: a long mail
     * takes longer than the store stays open by itself. What comes of them is
     * remembered, without what they say, and recorded when it is open again.
     */
    public synchronized void lock() {
        for (Outgoing o : outgoing.values()) {
            if (o.running > 0) {
                Unattended u = new Unattended();
                for (Map<String, Object> r : Folders.recipients(o.rec)) {
                    if ("sending".equals(r.get("status"))) {
                        u.running.add((String) r.get("address"));
                    }
                }
                unattended.put(o.id, u);
            }
        }
        if (mail != null) {
            mail.close();
            mail = null;
        }
        if (store != null) {
            store.close();
            store = null;
        }
        folders = null;
        movedAway = false;
        outgoing.clear(); // what waits goes on when the store is open again
        screenLocked = false;
        summaries.clear();
    }

    private Folders folders() {
        synchronized (this) {
            if (folders == null || screenLocked) {
                throw new ClientException(Reason.LOCKED, "locked");
            }
            return folders;
        }
    }

    private MailClient mail() {
        synchronized (this) {
            if (store == null || screenLocked) {
                throw new ClientException(Reason.LOCKED, "locked");
            }
            if (mail == null) {
                throw new IllegalStateException("the mail store could not be read; see the log");
            }
            return mail;
        }
    }

    /** The mail client, for what needs the network. */
    private synchronized MailClient connectedMail() {
        return connected(mail());
    }

    private synchronized MailClient connected(MailClient m) {
        if (movedAway) {
            throw new ClientException(Reason.MOVED_AWAY, "this mail has moved to another device");
        }
        if (!isConnected()) {
            throw new ClientException(Reason.NOT_CONNECTED, "not connected to I2P");
        }
        return m;
    }

    /** The mail client whether the screen is locked or not, for what shows nothing of the mail. */
    private synchronized MailClient mailBehindTheScreen() {
        if (mail == null) {
            throw new ClientException(Reason.LOCKED, "locked");
        }
        return mail;
    }

    // ---- locking when idle, and slowing down password guesses

    /** Something the user did: a request from the screen that was not a background refresh, or a mail program. */
    public synchronized void touch() {
        lockIfIdle();
        lastActivity = scheduler.now();
    }

    private void lockWhenIdle() {
        synchronized (this) {
            if (closed) {
                return;
            }
            lockIfIdle();
        }
        scheduler.schedule(IDLE_CHECK_MS, this::lockWhenIdle);
    }

    /**
     * Locks the store, or the screen alone ({@link ClientConfig#autoLock}),
     * after {@code autoLockMinutes} without activity, so that
     * a screen left open, or a script of another console application,
     * cannot use it for ever after one unlock. Asked on a timer, and before
     * anything is shown or counted as activity: timers stand still while a
     * phone or laptop sleeps, and whoever wakes it must not find the mail open.
     */
    private synchronized void lockIfIdle() {
        if (store == null || screenLocked || autoLockMinutes <= 0
                || scheduler.now() - lastActivity < autoLockMinutes * 60_000L) {
            return;
        }
        boolean screenOnly = config.autoLock() == ClientConfig.AutoLock.SCREEN;
        LOG.log(Level.INFO, "locking the " + (screenOnly ? "screen" : "mail store") + " after "
                + autoLockMinutes + " minutes without activity");
        if (screenOnly) {
            lockScreen();
        } else {
            lock();
        }
    }

    /**
     * Refuses a password attempt while the wait after earlier failures is not
     * over: 1 s after the third failure in a row, doubling up to 5 minutes.
     */
    private void checkUnlockAllowed() {
        long wait = (unlockAllowedAt - scheduler.now() + 999) / 1000;
        if (wait > 0) {
            throw new ClientException(Reason.TOO_MANY_ATTEMPTS, wait,
                    "too many wrong passwords; try again in " + wait + " s");
        }
    }

    private void passwordFailed() {
        failedUnlocks++;
        if (failedUnlocks >= 3) {
            long wait = Math.min(300_000L, 1000L << Math.min(20, failedUnlocks - 3));
            unlockAllowedAt = scheduler.now() + wait;
        }
    }

    /** Checks the password of the store without opening it again; a store without one takes any. */
    public synchronized void checkPassword(byte[] password) throws IOException {
        if (!hasPassword()) {
            return;
        }
        checkUnlockAllowed();
        try {
            LocalStore.open(mailDir(), password, random).close();
        } catch (PasswordIncorrectException e) {
            passwordFailed();
            throw new ClientException(Reason.WRONG_PASSWORD, "wrong password");
        }
        failedUnlocks = 0;
    }

    // ---- backups, and moving to another device

    /**
     * Writes everything that is in the store to one encrypted file: the
     * identities with their keys, mail, sent mail, drafts, contacts and
     * settings. {@link #restore} makes a store of it.
     *
     * <p>The addresses cannot be in use on two devices: whichever fetches a mail
     * first takes it off the network, and the other never sees it. So to go on
     * with another device, {@code move}: from then on this client keeps what it
     * has, but fetches and sends nothing, until {@link #useHereAgain}. It stops
     * before the file is written, so that no mail comes in between.
     *
     * @param password that of the store; one for the file if the store has none.
     *     It opens the backup
     * @param out not closed; whatever was written to it is no backup if this throws
     * @throws ClientException {@link Reason#BUSY} if mail is being fetched or sent, and {@code move}
     */
    public void backup(byte[] password, boolean move, OutputStream out) throws IOException {
        LocalStore s;
        boolean before;
        synchronized (this) {
            s = openStore();
            if (hasPassword()) {
                checkPassword(password);
            } else {
                checkLength(password);
            }
            before = movedAway;
            if (move && !movedAway) {
                if (!checking.isDone() || outgoing.values().stream().anyMatch(o -> o.running > 0)) {
                    throw new ClientException(Reason.BUSY, "mail is being fetched or sent; try again when it is done");
                }
                s = giveUp();
            }
        }
        boolean done = false;
        try (Backup.Writer w = new Backup.Writer(out, password, config.kdf().get(), random, scheduler.now(), move)) {
            s.backUp(w);
            done = true;
        } finally {
            if (!done && move && !before) {
                synchronized (this) {
                    if (store == s) {
                        folders.setSetting(MOVED_AWAY, false);
                        movedAway = false;
                        startUpkeep();
                    }
                }
            }
        }
    }

    /**
     * Stops all that uses the network for the store. What an answer still on
     * its way would write is written before this, or not at all: the store is
     * another object afterwards, and the old one is closed.
     */
    private LocalStore giveUp() throws IOException {
        folders.setSetting(MOVED_AWAY, true);
        byte[] mk = store.masterKeyBytes();
        try {
            lock();
            open(LocalStore.withKey(mailDir(), MasterKey.ofBytes(mk), random));
        } finally {
            Arrays.fill(mk, (byte) 0);
        }
        return store;
    }

    /**
     * Fetches and sends mail here again after {@link #backup} moved it away.
     * Only right if the other copy is no longer used, or never was. Mail that
     * came to that one is not here.
     */
    public synchronized void useHereAgain() throws IOException {
        openStore();
        if (movedAway && mail != null) {
            folders.setSetting(MOVED_AWAY, false);
            movedAway = false;
            renewAll(); // the bundles that are published may be of keys that only the other copy has
            startUpkeep();
        }
    }

    /**
     * Makes a store of a backup, and opens it. Its password is that of the
     * backup. There must be no store yet; if this throws, there is none.
     *
     * <p>Every identity gets a new encryption key, since what was published last
     * may be of a key that was made after the backup; not all at once, see {@link #renewAll}. Mail that was
     * waiting to be sent goes out if the store was moved here; otherwise it
     * has probably gone out from there, and is shown as interrupted.
     *
     * @param from not closed
     */
    public void restore(byte[] password, InputStream from) throws IOException {
        synchronized (this) {
            checkNoStore();
            if (restoring) {
                throw new ClientException(Reason.BUSY, "a backup is being restored");
            }
            restoring = true;
        }
        LocalStore s = null;
        try (Backup.Reader r = new Backup.Reader(from, password)) {
            s = LocalStore.restore(mailDir(), r, password, config.kdf().get(), random);
            Folders f = new Folders(s);
            f.setSetting(MOVED_AWAY, false);
            f.setSetting(RENEW_KEYS, true);
            if (!r.moved()) {
                forgetOutbox(f);
            }
            synchronized (this) {
                checkNoStore();
                if (closed) {
                    throw new IOException("closed");
                }
                s.install(mailDir());
                open(s);
                s = null;
            }
        } catch (PasswordIncorrectException e) {
            throw new ClientException(Reason.WRONG_PASSWORD, "wrong password, or the file is damaged");
        } catch (BackupException e) {
            throw new ClientException(e.newer() ? Reason.NEWER_BACKUP : Reason.BAD_BACKUP, e.getMessage());
        } finally {
            if (s != null) {
                s.discard();
            }
            synchronized (this) {
                restoring = false;
            }
        }
    }

    private void checkNoStore() {
        if (initialized()) {
            throw new ClientException(Reason.ALREADY_SET_UP, "a store exists already; unlock it");
        }
    }

    private static void forgetOutbox(Folders f) throws IOException {
        for (String id : f.outbox()) {
            Map<String, Object> rec = f.sent(id);
            if (rec != null) {
                for (Map<String, Object> r : Folders.recipients(rec)) {
                    if (!"sent".equals(r.get("status")) && !"failed".equals(r.get("status"))) {
                        failed(r, "interrupted");
                    }
                }
                f.putSent(id, rec);
            }
            f.setInOutbox(id, false);
        }
    }

    // ---- settings

    public Settings settings() throws IOException {
        Folders f = folders();
        return new Settings(f.keepSentContent(), f.autoLockMinutes(), relayMode(f),
                !Boolean.FALSE.equals(f.setting("delayDeletions", true)),
                Boolean.TRUE.equals(f.setting("confirmDelivery", false)));
    }

    /** The relay setting; anything unknown counts as the strictest. */
    private static RelayMode relayMode(Folders f) throws IOException {
        RelayMode m = RelayMode.of(f.setting("relays", RelayMode.AUTO.key()));
        return m == null ? RelayMode.ALWAYS : m;
    }

    /** Reads the privacy settings and applies them to the mail client. */
    private synchronized void applyPrivacySettings() {
        try {
            Folders f = folders;
            relayMode = relayMode(f);
            confirmDelivery = Boolean.TRUE.equals(f.setting("confirmDelivery", false));
            if (mail != null) {
                mail.setDeletionDelay(Boolean.FALSE.equals(f.setting("delayDeletions", true))
                        ? Duration.ZERO : DELETION_DELAY);
            }
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "cannot read the privacy settings; using the defaults", e);
        }
    }

    public void setRelays(RelayMode mode) throws IOException {
        folders().setSetting("relays", mode.key());
        applyPrivacySettings();
    }

    public void setDelayDeletions(boolean delay) throws IOException {
        folders().setSetting("delayDeletions", delay);
        applyPrivacySettings();
    }

    public void setConfirmDelivery(boolean confirm) throws IOException {
        folders().setSetting("confirmDelivery", confirm);
        applyPrivacySettings();
    }

    /**
     * Changes whether the content of sent mail is kept; with {@code forgetOld},
     * also removes it from mail already sent (not from mail still to be sent
     * or failed, which may be sent again).
     */
    public void setKeepSentContent(boolean keep, boolean forgetOld) throws IOException {
        Folders f = folders();
        synchronized (this) {
            f.setKeepSentContent(keep);
            if (!keep && forgetOld) {
                for (String id : f.sentIds()) {
                    Map<String, Object> rec = f.sent(id);
                    if (rec != null && !outgoing.containsKey(id) && allSent(rec) && rec.remove("message") != null) {
                        f.putSent(id, rec);
                    }
                }
            }
        }
    }

    /** Sets the auto-lock time: 0 (never) or 5 to 1440 minutes. */
    public void setAutoLockMinutes(int minutes) throws IOException {
        if (minutes != 0 && (minutes < 5 || minutes > 1440)) {
            throw new ClientException(Reason.BAD_SETTING, "autoLockMinutes is 0 or 5 to 1440");
        }
        Folders f = folders();
        synchronized (this) {
            f.setAutoLockMinutes(minutes);
            autoLockMinutes = minutes;
        }
    }

    // ---- mail the user does not want

    private boolean unwanted(Identity id, Address signer) {
        return signer == null ? noAnonymous.contains(id.address().toString()) : blocked.contains(signer.toString());
    }

    /** If the lists cannot be read, all mail is taken: better too much than too little. */
    private synchronized void readUnwanted() {
        try {
            blocked = Set.copyOf(folders.addresses(BLOCKED));
            noAnonymous = Set.copyOf(folders.addresses(NO_ANONYMOUS));
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "cannot read whom not to take mail from; all of it is taken", e);
            blocked = Set.of();
            noAnonymous = Set.of();
        }
    }

    /** The addresses whose mail is dropped, the last blocked first. */
    public List<String> blocked() throws IOException {
        List<String> out = new ArrayList<>(folders().addresses(BLOCKED));
        java.util.Collections.reverse(out);
        return out;
    }

    /**
     * Drops mail signed by {@code address} from now on, for every identity, or
     * takes it again. What came before stays. The sender cannot tell; but
     * nothing keeps them from writing under another address.
     *
     * @param address {@code tg1...}, with or without the domain
     */
    public void setBlocked(String address, boolean block) throws IOException {
        Folders f = folders();
        synchronized (this) {
            f.setAddress(BLOCKED, Recipients.parse(address).toString(), block);
            readUnwanted();
        }
    }

    /** Whether the identity takes mail that is not signed. */
    public boolean takesAnonymous(String identity) throws IOException {
        return !folders().addresses(NO_ANONYMOUS).contains(identity(identity).address().toString());
    }

    /** Drops anonymous mail to the identity from now on, or takes it again. The sender cannot tell. */
    public void setTakesAnonymous(String identity, boolean take) throws IOException {
        String a = identity(identity).address().toString();
        Folders f = folders();
        synchronized (this) {
            f.setAddress(NO_ANONYMOUS, a, !take);
            readUnwanted();
        }
    }

    /**
     * Whether those who are answered may write to a private mailbox from then
     * on, as is usual; see {@link MailClient#setOffersPrivateMailbox}. Not
     * kept over a lock or a restart.
     */
    public void setOffersPrivateMailbox(boolean offers) {
        mail().setOffersPrivateMailbox(offers);
    }

    /** Drops what is kept of someone who wrote to {@code identity} or was written to; see {@link MailClient#forget}. */
    public void forget(String identity, String who) {
        try {
            mail().forget(identity(identity), Address.parse(who));
        } catch (InvalidAddressException e) {
            throw new ClientException(Reason.BAD_ADDRESS, "not an address: " + who);
        }
    }

    /**
     * Asks more or less work of those who write to the identity's public
     * mailbox, that is, of everybody it has not answered. See
     * {@link MailClient#changePow}.
     *
     * @param bits from {@link #USUAL_WORK} to {@link #MOST_WORK}
     */
    public void setWork(String identity, int bits) {
        if (bits < USUAL_WORK || bits > MOST_WORK) {
            throw new ClientException(Reason.BAD_SETTING, "the work is " + USUAL_WORK + " to " + MOST_WORK + " bits");
        }
        MailClient m = mail();
        Identity id = identity(identity);
        if (id.pow() != bits) {
            m.changePow(id, bits);
            publish(m, id);
        }
    }

    // ---- the address book, and documents of the application

    /** The address book, by name. */
    public List<ContactEntry> contacts() throws IOException {
        List<ContactEntry> out = new ArrayList<>();
        for (Map<String, Object> c : folders().contacts()) {
            out.add(new ContactEntry(String.valueOf(c.get("name")), String.valueOf(c.get("address"))));
        }
        return out;
    }

    /**
     * Adds someone to the address book, or renames the one with that address.
     *
     * @param name if blank, the start of the address is taken
     * @param address {@code tg1...}, with or without the domain
     */
    public void putContact(String name, String address) throws IOException {
        String a = Recipients.parse(address).toString();
        folders().putContact(name.isBlank() ? a.substring(0, 12) : name.strip(), a);
    }

    public void deleteContact(String address) throws IOException {
        folders().deleteContact(address);
    }

    /** The mail being written, the last saved first. */
    public List<Draft> drafts() throws IOException {
        List<Draft> out = folders().drafts();
        out.sort(Comparator.comparingLong(Draft::saved).reversed());
        return out;
    }

    /**
     * Keeps a mail that is being written, in place of what was kept of it
     * before; the time in it does not matter.
     *
     * @return as it was saved, with its ID if it had none
     */
    public Draft saveDraft(Draft d) throws IOException {
        Draft saved = new Draft(d.id() == null ? newId() : hexId(d.id()), scheduler.now(), d.from(), d.signed(), d.to(),
                d.cc(), d.bcc(), d.subject(), d.text(), d.answers());
        folders().putDraft(saved);
        return saved;
    }

    public void deleteDraft(String id) throws IOException {
        folders().deleteDraft(hexId(id));
    }

    /**
     * A JSON document the application keeps in the encrypted store, as
     * {@link Json} reads it, or {@code null} if there is none.
     */
    public Object document(String name) throws IOException {
        return folders().document(name);
    }

    /** Writes a document of the application, or deletes it for {@code null}. */
    public void setDocument(String name, Object value) throws IOException {
        folders().setDocument(name, value);
    }

    // ---- identities

    /** The identities, oldest first. */
    public List<Identity> identities() {
        return List.copyOf(mail().identities());
    }

    /** The identity with that address ({@code tg1...}, without the domain). */
    public Identity identity(String address) {
        for (Identity id : mail().identities()) {
            if (id.address().toString().equals(address)) {
                return id;
            }
        }
        throw new ClientException(Reason.NO_SUCH_IDENTITY, "no such identity");
    }

    /** An identity that got a new address, because the one it had is of the form used until 0.3.0. */
    public record NewAddress(String name, String old, String address) {
    }

    /** The own addresses that are new since 0.3.0, until {@link #newAddressesSeen} says that the user knows. */
    public List<NewAddress> newAddresses() throws IOException {
        List<NewAddress> out = new ArrayList<>();
        if (!Boolean.TRUE.equals(folders().setting(NEW_ADDRESSES_SEEN, false))) {
            for (Identity id : identities()) {
                if (id.oldAddress() != null) {
                    out.add(new NewAddress(id.name(), id.oldAddress().toString(), id.address().toString()));
                }
            }
        }
        return out;
    }

    public void newAddressesSeen() throws IOException {
        folders().setSetting(NEW_ADDRESSES_SEEN, true);
    }

    /**
     * The copy of the reserve key of an address, to write down or print
     * ({@link ReserveCopy#grouped}). Whoever has it can take the address over.
     *
     * @param password that of the store; anything if it has none
     */
    public ReserveCopy reserveCopy(String address, byte[] password) throws IOException {
        checkPassword(password);
        Identity id = identity(address);
        if (!id.hasReserveKey()) {
            throw new ClientException(Reason.NO_RESERVE_KEY, "the reserve key is not here any more");
        }
        return mail().reserveCopy(id);
    }

    /**
     * Checks what the user has typed or scanned from their copy.
     *
     * @param forget whether to erase the reserve key from this device then: from now on only the copy can replace the
     *     signing key, and whoever steals the device cannot
     * @throws ClientException if it is not a copy, or not of this address; then nothing is erased
     */
    public void checkReserveCopy(String address, String copy, boolean forget) {
        ReserveCopy c = parsed(copy);
        try {
            MailClient m = mail();
            Identity id = identity(address);
            if (!(forget ? m.forgetReserveKey(id, c) : m.checkReserveCopy(id, c))) {
                throw new ClientException(Reason.OTHER_COPY, "the copy is of another address");
            }
        } finally {
            c.destroy();
        }
    }

    private static ReserveCopy parsed(String copy) {
        try {
            return ReserveCopy.parse(copy);
        } catch (InvalidAddressException e) {
            throw new ClientException(Reason.BAD_COPY, e.getMessage());
        }
    }

    /** Whether a key is being replaced or an address recovered: each takes seconds, and one at a time is enough. */
    private boolean replacing;

    private <T> T replacing(java.util.function.Function<MailClient, T> work) {
        MailClient m;
        synchronized (this) {
            m = mail();
            if (movedAway) {
                throw new ClientException(Reason.MOVED_AWAY, "this mail has moved to another device");
            }
            if (replacing) {
                throw new ClientException(Reason.BUSY, "another key is being made");
            }
            replacing = true;
        }
        try {
            return work.apply(m);
        } catch (IllegalStateException | IllegalArgumentException e) {
            synchronized (this) {
                if (mail != m) {
                    throw new ClientException(Reason.LOCKED, "locked"); // meanwhile: nothing was changed
                }
            }
            throw e;
        } finally {
            synchronized (this) {
                replacing = false;
            }
        }
    }

    /**
     * Replaces the signing key of an address, for a user whose device or keys
     * may have been stolen ({@link MailClient#replaceSigningKey}); the address
     * stays. Takes some seconds on a phone. The key is published as soon as
     * there is a connection.
     *
     * @param password that of the store; anything if it has none
     * @param copy the copy of the reserve key, or {@code null} to use the one on this device
     */
    public void replaceSigningKey(String address, byte[] password, String copy) throws IOException {
        checkPassword(password);
        Identity id = identity(address);
        ReserveCopy c = copy == null ? null : parsed(copy);
        try {
            if (c == null && !id.hasReserveKey()) {
                throw new ClientException(Reason.NO_RESERVE_KEY, "the reserve key is not here any more");
            }
            MailClient m = replacing(x -> {
                if (!x.replaceSigningKey(id, c)) {
                    throw new ClientException(Reason.OTHER_COPY, "the copy is of another address");
                }
                return x;
            });
            publish(m, id);
        } finally {
            if (c != null) {
                c.destroy();
            }
        }
    }

    /** Which address the copy of a reserve key is of, to show before {@link #recoverIdentity}. */
    public String addressOf(String copy) {
        ReserveCopy c = parsed(copy);
        try {
            return c.address().toString();
        } finally {
            c.destroy();
        }
    }

    /**
     * Gets an address back from the copy of its reserve key alone, with new
     * keys ({@link MailClient#recoverIdentity}). Takes some seconds on a phone.
     */
    public Identity recoverIdentity(String name, String copy) {
        ReserveCopy c = parsed(copy);
        try {
            String address = c.address().toString();
            if (identities().stream().anyMatch(i -> i.address().toString().equals(address))) {
                throw new ClientException(Reason.ADDRESS_HERE, "this address is here already");
            }
            Identity[] id = new Identity[1];
            MailClient m = replacing(x -> {
                id[0] = x.recoverIdentity(name, c);
                return x;
            });
            publish(m, id[0]);
            return id[0];
        } finally {
            c.destroy();
        }
    }

    /** Whether the key of an address was replaced on another device ({@link MailClient#replacedElsewhere}). */
    public boolean replacedElsewhere(String address) {
        return mail().replacedElsewhere(identity(address));
    }

    /** Someone to tell of a replaced key; {@code name} is that in the address book, or {@code null}. */
    public record Correspondent(String address, String name) {
    }

    /** Those who have had signed mail from {@code address} in the last half year, by name. */
    public List<Correspondent> correspondents(String address) throws IOException {
        Map<String, String> names = names();
        List<Correspondent> out = new ArrayList<>();
        List<String> blocked = blocked();
        for (Address a : mail().correspondents(identity(address))) {
            if (blocked.contains(a.toString())) {
                continue; // whoever is blocked is not told that anybody is here
            }
            out.add(new Correspondent(a.toString(), names.get(a.toString())));
        }
        out.sort(java.util.Comparator.comparing((Correspondent c) -> c.name() == null)
                .thenComparing(c -> c.name() == null ? c.address() : c.name().toLowerCase(Locale.ROOT)));
        return out;
    }

    /**
     * Sends the same signed mail to each of {@code to}, at random times within a
     * day: together, they would show who belongs to whom. None is told
     * of the others.
     *
     * @return the ID of the sent record
     */
    public String tell(String from, List<String> to, String subject, String text) throws IOException {
        Identity id = identity(from);
        Map<Address, SentMail.Kind> rcpts = new LinkedHashMap<>();
        for (String a : to) {
            rcpts.putAll(new Recipients(List.of(), List.of(), List.of(a)).checked());
        }
        if (rcpts.isEmpty()) {
            throw new ClientException(Reason.BAD_ADDRESS, "nobody to tell");
        }
        byte[] message = Mime.compose(id.name(), id.address().toMailAddress(), List.of(), List.of(), Map.of(), subject, text,
                List.of(), scheduler.now(), random);
        return send(id, null, rcpts, message, subject, true, TELL_SPREAD_MS);
    }

    /** Whether to tell the user once that they should write down the reserve key of an address. */
    public boolean reserveHint() throws IOException {
        if (Boolean.TRUE.equals(folders().setting(RESERVE_HINT_SEEN, false))) {
            return false;
        }
        long before = scheduler.now() - RESERVE_HINT_AFTER_MS;
        return identities().stream().anyMatch(i -> i.copied() == 0 && i.hasReserveKey() && i.keys().get(0).from() <= before);
    }

    public void reserveHintSeen() throws IOException {
        folders().setSetting(RESERVE_HINT_SEEN, true);
    }

    /** Creates an identity; its key bundle is published once the node has peers. */
    public Identity createIdentity(String name) {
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
            if (closed || mail != m || movedAway) {
                return;
            }
            if (!isConnected() || node.dht().routingTable().size() == 0) {
                scheduler.schedule(PUBLISH_WAIT_MS, () -> publish(m, id));
                return;
            }
        }
        m.publishBundle(id).whenComplete((v, e) -> {
            if (e != null) {
                LOG.log(Level.WARNING, "could not publish a key bundle"
                        + "; trying again at the next hourly maintenance", e);
            }
        });
    }

    /** Publishes the key bundle of an identity again now. */
    public void republish(String address) {
        publish(mail(), identity(address));
    }

    public void renameIdentity(String address, String name) {
        mail().renameIdentity(identity(address), name);
    }

    /**
     * Deletes an identity from this device (see MailClient.deleteIdentity).
     * Refused while mail is being fetched, or a mail from it is being sent;
     * its sent copies stay. What the application keeps for it (see
     * {@link #setDocument}) is for the application to delete.
     */
    public void deleteIdentity(String address, byte[] password) throws IOException {
        checkPassword(password);
        Identity id = identity(address);
        MailClient m = mail();
        Folders f = folders();
        String prefix = id.address().toString() + "_";
        synchronized (this) {
            if (!checking.isDone()) {
                throw new ClientException(Reason.BUSY, "mail is being fetched; try again when it is done");
            }
            for (Outgoing o : outgoing.values()) {
                if (id.address().toString().equals(o.rec.get("from"))) {
                    throw new ClientException(Reason.BUSY, "a mail from this identity is still being sent");
                }
            }
            m.deleteIdentity(id);
            f.setAddress(NO_ANONYMOUS, id.address().toString(), false);
            readUnwanted();
            summaries.keySet().removeIf(k -> k.startsWith(prefix));
        }
        for (String k : f.seen()) {
            if (k.startsWith(prefix)) {
                f.setSeen(k, false);
            }
        }
        Map<String, Place> places = f.places();
        if (places.keySet().removeIf(k -> k.startsWith(prefix))) {
            f.setPlaces(places);
        }
    }

    // ---- received mail

    /** The messages of an identity, newest first. */
    public List<MessageSummary> messages(String address) throws IOException {
        return allMessages(address).stream().filter(m -> m.place() == Place.INBOX).collect(Collectors.toList());
    }

    /** The messages of an identity that were deleted, but not for good; newest first. */
    public List<MessageSummary> trash(String address) throws IOException {
        return allMessages(address).stream().filter(m -> m.place() != Place.INBOX).collect(Collectors.toList());
    }

    /** The messages of an identity wherever they are, newest first. */
    public List<MessageSummary> allMessages(String address) throws IOException {
        Identity id = identity(address);
        MailClient m = mail();
        Set<String> seen = folders().seen();
        Map<String, Place> places = folders().places();
        List<MessageSummary> out = new ArrayList<>();
        for (Bytes32 msid : m.messageIds(id)) {
            String key = key(id, msid);
            MessageSummary s;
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
                    LOG.log(Level.WARNING, "cannot read the MIME structure of " + msid, e);
                    p = new Mime.Parsed(null, null, null, "(unreadable)", null, "", List.of());
                }
                s = new MessageSummary(msid.toHex(), p.from(), r.signer() == null ? null : r.signer().toString(),
                        p.subject(), p.date(), r.received(), p.attachments().size(), r.message().length, false,
                        Place.INBOX);
                synchronized (this) {
                    summaries.put(key, s);
                }
            }
            out.add(new MessageSummary(s.id(), s.from(), s.signer(), s.subject(), s.date(), s.received(),
                    s.attachments(), s.size(), seen.contains(key), places.getOrDefault(key, Place.INBOX)));
        }
        out.sort(Comparator.comparingLong(MessageSummary::received).reversed());
        return out;
    }

    /**
     * The messages of an identity in which all of these words are found, newest
     * first: in the subject, the text, the names of attachments, or the sender's
     * address, name in the contacts, or From header. It reads the mail from the
     * store, which takes a while with much of it.
     */
    public List<MessageSummary> search(String address, String words) throws IOException {
        Search search = new Search(words);
        Map<String, String> names = names();
        List<MessageSummary> out = new ArrayList<>();
        for (MessageSummary m : messages(address)) {
            Search.Looking l = search.look().in(m.subject()).address(m.signer()).in(names.get(m.signer()))
                    .in(m.from() == null ? null : m.from().replaceAll("<[^>]*>", ""));
            try {
                if (l.found() || l.in(Mime.parse(message(address, m.id()).message())).found()) {
                    out.add(m);
                }
            } catch (ClientException e) {
                if (e.reason() != Reason.NO_SUCH_MESSAGE) { // deleted meanwhile
                    throw e;
                }
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "cannot look into " + m.id(), e);
            }
        }
        return out;
    }

    /** As {@link #search}, in sent mail: with whom it went to instead of the sender. */
    public List<SentMail> searchSent(String words) throws IOException {
        Search search = new Search(words);
        Map<String, String> names = names();
        List<SentMail> out = new ArrayList<>();
        for (SentMail m : sent()) {
            Search.Looking l = search.look().in(m.subject());
            m.recipients().forEach(r -> l.address(r.address()).in(names.get(r.address())));
            byte[] content = l.found() || !m.kept() ? null : contentIfThere(m.id());
            if (l.found() || content != null && l.in(Mime.parse(content)).found()) {
                out.add(m);
            }
        }
        return out;
    }

    private byte[] contentIfThere(String id) throws IOException {
        Map<String, Object> rec = record(folders(), id);
        return rec != null && rec.get("message") instanceof String b64 ? Base64.getDecoder().decode(b64) : null;
    }

    /** The names in the address book, by address. */
    private Map<String, String> names() throws IOException {
        Map<String, String> out = new HashMap<>();
        contacts().forEach(c -> out.put(c.address(), c.name()));
        return out;
    }

    private static String key(Identity id, Bytes32 msid) {
        return id.address().toString() + "_" + msid.toHex();
    }

    /** A message; {@link Mime} reads it. */
    public ReceivedMessage message(String address, String msid) throws IOException {
        ReceivedMessage r = mail().message(identity(address), parseId(msid));
        if (r == null) {
            throw new ClientException(Reason.NO_SUCH_MESSAGE, "no such message");
        }
        return r;
    }

    /** Marks a message as opened or not. */
    public void setSeen(String address, String msid, boolean seen) throws IOException {
        Identity id = identity(address);
        folders().setSeen(key(id, parseId(msid)), seen);
    }

    /** Where a message is, or {@code null} if it is not there. */
    public Place place(String address, String msid) throws IOException {
        Identity id = identity(address);
        Bytes32 m = parseId(msid);
        return mail().hasMessage(id, m) ? folders().places().getOrDefault(key(id, m), Place.INBOX) : null;
    }

    /** Puts a message in the trash, or back in the inbox. */
    public void setPlace(String address, String msid, Place place) throws IOException {
        Identity id = identity(address);
        Bytes32 m = parseId(msid);
        if (!mail().hasMessage(id, m)) {
            throw new ClientException(Reason.NO_SUCH_MESSAGE, "no such message");
        }
        folders().setPlace(key(id, m), place);
    }

    /** Deletes everything in the trash of an identity for good. */
    public void emptyTrash(String address) throws IOException {
        for (MessageSummary m : trash(address)) {
            deleteMessage(address, m.id());
        }
    }

    /** Deletes a message from this device for good, wherever it is; the network was told to delete it when it was received. */
    public void deleteMessage(String address, String msid) throws IOException {
        Identity id = identity(address);
        Bytes32 m = parseId(msid);
        mail().deleteMessage(id, m);
        folders().setSeen(key(id, m), false);
        folders().setPlace(key(id, m), Place.INBOX); // which forgets it
        synchronized (this) {
            summaries.remove(key(id, m));
        }
    }

    /**
     * Reads every mailbox of every identity now, in the background, unless a
     * check started here is still running: a long mail takes a while to fetch,
     * and a second poll would fetch the same packets again. Works while the
     * screen is locked.
     *
     * @return completes when every mailbox was read, or could not be read
     *     twice: then {@link Status#checkIncomplete} says so; at once if the mail
     *     has moved to another device
     */
    public CompletableFuture<Void> check() {
        return check(false);
    }

    /**
     * As {@link #check()}; with {@code quick}, mailboxes of the days before and
     * after today are left out unless it is an hour since they were read: for
     * a check that is repeated every few minutes.
     */
    public CompletableFuture<Void> check(boolean quick) {
        MailClient m;
        synchronized (this) {
            m = mailBehindTheScreen();
            if (movedAway) {
                return CompletableFuture.completedFuture(null);
            }
            connectNow(); // whoever asks for mail wants the router back
            connected(m);
        }
        CompletableFuture<Void> done;
        Folders f;
        synchronized (this) {
            if (!checking.isDone()) {
                return checking;
            }
            List<CompletableFuture<?>> fs = new ArrayList<>();
            for (Identity id : m.identities()) {
                // once more if a mailbox could not be read: datagrams get lost
                fs.add(m.poll(id, quick).handle((r, e) -> e == null ? CompletableFuture.completedFuture(r) : m.poll(id, quick))
                        .thenCompose(poll -> poll));
            }
            done = CompletableFuture.allOf(fs.toArray(new CompletableFuture<?>[0])).handle((v, e) -> {
                if (e != null) {
                    LOG.log(Level.INFO, "not every mailbox could be read", e);
                }
                synchronized (this) {
                    checkIncomplete = e != null;
                }
                return null;
            });
            checking = done;
            f = folders;
        }
        checkDeliveries(m, f);
        return done;
    }

    /** The long mails that are arriving, as far as this device knows by itself; see {@link MailClient#incoming}. */
    public List<MailClient.Incoming> incoming(String address) throws IOException {
        return mail().incoming(identity(address));
    }

    /** Gives up a long mail of which some parts never came, and deletes those that did. */
    public void dropIncoming(String address, String msid) throws IOException {
        mail().dropIncoming(identity(address), parseId(msid));
    }

    /** How many messages in the inboxes were not opened yet, for a notification; also while the screen is locked. */
    public int unseen() throws IOException {
        MailClient m;
        Folders f;
        synchronized (this) {
            m = mailBehindTheScreen();
            f = folders;
        }
        int n = 0;
        for (Identity id : m.identities()) {
            n += unseen(m, f, id);
        }
        return n;
    }

    /** As {@link #unseen()}, in the inbox of one address, for a screen. */
    public int unseen(String address) throws IOException {
        return unseen(mail(), folders(), identity(address));
    }

    private static int unseen(MailClient m, Folders f, Identity id) throws IOException {
        Set<String> seen = f.seen();
        Set<String> elsewhere = f.places().keySet();
        int n = 0;
        for (Bytes32 msid : m.messageIds(id)) {
            if (!seen.contains(key(id, msid)) && !elsewhere.contains(key(id, msid))) {
                n++;
            }
        }
        return n;
    }

    /**
     * When all mailboxes of an address were read the last time, or 0 if they
     * were not since the store was opened: mail that came later is not here yet.
     */
    public long lastCheck(String address) {
        return mail().lastPoll(identity(address));
    }

    /**
     * Whether a mail is being sent, or copies of it wait that go out within a
     * quarter of an hour; also while the screen is locked. Copies that wait
     * for longer ({@link #tell}) are no reason to keep a device awake.
     */
    public synchronized boolean sending() {
        long soon = scheduler.now() + BCC_SPREAD_MS;
        return outgoing.values().stream().anyMatch(o -> o.running > 0 || Folders.recipients(o.rec).stream()
                .anyMatch(r -> "waiting".equals(r.get("status"))
                        && !(r.get("due") instanceof Number due && due.longValue() > soon)));
    }

    /**
     * How many parts of the copies that are being sent were stored so far.
     * While it changes, sending gets on; it drops when a copy is done with.
     */
    public synchronized int storedParts() {
        int n = 0;
        for (Sending s : sendings.values()) {
            n += s.stored();
        }
        return n;
    }

    public synchronized boolean checking() {
        return !checking.isDone();
    }

    private static Bytes32 parseId(String hex) {
        try {
            return Bytes32.fromHex(hex);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new ClientException(Reason.BAD_ID, "bad message id");
        }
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
                if (rec == null || !(rec.get("time") instanceof Number t)
                        || now - t.longValue() > Protocol.RETENTION.toMillis()) {
                    continue;
                }
                for (Map<String, Object> r : Folders.recipients(rec)) {
                    if (r.get("confirmKeys") instanceof List<?> keys && !r.containsKey("delivered")) {
                        m.delivered(bytes32(keys), bytes32((List<?>) r.get("confirmDvs"))).thenAccept(ok -> {
                            if (ok) {
                                delivered(f, id, r.get("address"));
                            }
                        });
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "cannot check deliveries", e);
        }
    }

    private static List<Bytes32> bytes32(List<?> hex) {
        List<Bytes32> out = new ArrayList<>();
        for (Object h : hex) {
            out.add(Bytes32.fromHex((String) h));
        }
        return out;
    }

    private synchronized void delivered(Folders f, String id, Object address) {
        if (folders != f) {
            return;
        }
        try {
            Map<String, Object> rec = record(f, id);
            if (rec == null) {
                return; // deleted meanwhile
            }
            for (Map<String, Object> r : Folders.recipients(rec)) {
                if (r.get("address").equals(address)) {
                    r.put("delivered", scheduler.now());
                }
            }
            f.putSent(id, rec);
        } catch (IOException e) {
            LOG.log(Level.WARNING, "cannot record a delivery", e);
        }
    }

    // ---- sending

    /**
     * Composes a mail and sends it in the background; {@link #sent} shows how
     * it goes.
     *
     * @param fromAddress an identity, or {@code null} for anonymous mail
     * @param to {@code tg1...}, with or without the domain
     * @return the ID of the sent record
     */
    public String send(String fromAddress, String to, String subject, String text, List<Mime.Attachment> attachments,
            boolean signed) throws IOException {
        return send(fromAddress, Recipients.to(to), subject, text, attachments, signed, null);
    }

    /**
     * The received message a new one answers, so that mail programs can show
     * them together.
     *
     * @param identity the identity that received it
     */
    public record Answered(String identity, String msid) {
    }

    /**
     * As above, to several. All of them get the same mail, each a copy of
     * their own, and see who is under To and Cc. Those under Bcc get theirs
     * up to a quarter of an hour later.
     *
     * @param answers the message this one answers, or {@code null}; left out
     *     unless the mail is signed by the identity that received it
     */
    public String send(String fromAddress, Recipients to, String subject, String text,
            List<Mime.Attachment> attachments, boolean signed, Answered answers) throws IOException {
        Identity from = fromAddress == null ? null : identity(fromAddress);
        Map<Address, SentMail.Kind> rcpts = to.checked();
        if (signed && from == null) {
            throw new ClientException(Reason.ANONYMOUS_SIGNED, "anonymous mail cannot be signed");
        }
        Map<String, String> more = new LinkedHashMap<>();
        // an anonymous one must not say what the sender had received, nor one from another identity whose it is
        if (answers != null && signed && answers.identity().equals(fromAddress)) {
            ReceivedMessage m = mail().message(from, parseId(answers.msid()));
            if (m != null) { // it may have been deleted since
                String id = HeaderFilter.messageId(parseId(answers.msid()));
                more.put("In-Reply-To", id);
                more.put("References", references(HeaderFilter.header(m.message(), "references"), id));
            }
        }
        byte[] message = Mime.compose(from == null ? null : from.name(),
                from == null ? null : from.address() + "@" + Address.MAIL_DOMAIN,
                mailAddresses(rcpts, SentMail.Kind.TO), mailAddresses(rcpts, SentMail.Kind.CC), more, subject, text,
                attachments, scheduler.now(), random);
        return send(from, null, rcpts, message, subject, signed);
    }

    private static List<String> mailAddresses(Map<Address, SentMail.Kind> all, SentMail.Kind kind) {
        List<String> out = new ArrayList<>();
        all.forEach((a, k) -> {
            if (k == kind) {
                out.add(a.toMailAddress());
            }
        });
        return out;
    }

    /** The References of an answer: those of the message it answers, the first and the latest if they are many. */
    private static String references(String before, String id) {
        List<String> ids = new ArrayList<>();
        Matcher m = MESSAGE_ID.matcher(before == null ? "" : before);
        while (m.find()) {
            ids.add(m.group());
        }
        ids.remove(id);
        ids.add(id);
        while (ids.size() > MAX_REFERENCES) {
            ids.remove(1);
        }
        return String.join(" ", ids);
    }

    /**
     * Sends a message composed elsewhere, such as one a mail program gave over
     * SMTP.
     *
     * @param fromAddress the identity, or {@code null} for anonymous mail
     * @param via the identity whose account it was sent through, or {@code null}
     */
    public String sendMessage(String fromAddress, String via, Recipients to, byte[] message, String subject,
            boolean signed) throws IOException {
        Identity from = fromAddress == null ? null : identity(fromAddress);
        return send(from, via, to.checked(), message, subject, signed && from != null);
    }

    private String send(Identity from, String via, Map<Address, SentMail.Kind> to, byte[] message, String subject,
            boolean signed) throws IOException {
        return send(from, via, to, message, subject, signed, 0);
    }

    /** @param spread within which time all copies go out, in milliseconds; 0 for that of blind ones */
    private String send(Identity from, String via, Map<Address, SentMail.Kind> to, byte[] message, String subject,
            boolean signed, long spread) throws IOException {
        // not for those who are told of a key one by one: it would tell each that there are others
        if (signed && to.size() > 1 && spread == 0 && HeaderFilter.header(message, "references") == null
                && HeaderFilter.header(message, "in-reply-to") == null) {
            // Each copy has its own Message-ID, so that a recipient cannot send another one a mail that would
            // be taken for theirs. What they have in common is this, and mail programs put the answers together.
            message = Bytes.concat(("References: " + HeaderFilter.messageId(Bytes32.random(random)) + "\r\n")
                    .getBytes(StandardCharsets.US_ASCII), message);
        }
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("from", from == null ? null : from.address().toString());
        if (via != null) {
            rec.put("via", via);
        }
        rec.put("subject", subject);
        rec.put("signed", signed);
        if (spread > 0) {
            rec.put("spread", spread);
        }
        List<Map<String, Object>> rs = new ArrayList<>();
        to.forEach((a, k) -> {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("address", a.toString());
            r.put("kind", k.name().toLowerCase(Locale.ROOT));
            rs.add(r);
        });
        rec.put("recipients", rs);
        rec.put("message", Base64.getEncoder().encodeToString(message));
        String id = newId();
        dispatch(new Outgoing(id, folders(), rec, from, message), rs);
        return id;
    }

    private String newId() {
        byte[] id = new byte[16];
        random.nextBytes(id);
        return Bytes.toHex(id);
    }

    /** Sends a recorded mail again: to those it could not be sent to, or to all if there are none. */
    public String retry(String id) throws IOException {
        synchronized (this) {
            Folders f = folders();
            Outgoing o = outgoing.get(hexId(id));
            Map<String, Object> rec = o != null ? o.rec : f.sent(id);
            if (rec == null) {
                throw new ClientException(Reason.NO_SUCH_MESSAGE, "no such sent mail");
            }
            List<Map<String, Object>> again = new ArrayList<>();
            for (Map<String, Object> r : Folders.recipients(rec)) {
                if ("failed".equals(r.get("status")) || o == null && "sending".equals(r.get("status"))) {
                    again.add(r);
                }
            }
            if (o != null && again.isEmpty()) {
                throw new ClientException(Reason.BUSY, "still sending");
            }
            if (o == null) {
                String fromAddress = (String) rec.get("from");
                Identity from = fromAddress == null ? null : identity(fromAddress);
                if (!(rec.get("message") instanceof String b64)) {
                    throw new ClientException(Reason.CONTENT_NOT_KEPT, "the content of this mail was not kept");
                }
                o = new Outgoing(id, f, rec, from, Base64.getDecoder().decode(b64));
            }
            dispatch(o, again.isEmpty() ? Folders.recipients(rec) : again);
            return id;
        }
    }

    /** What came of a copy: one of the two is {@code null}. */
    private record Result(MailClient.SendResult sent, Throwable error) {
    }

    /** The copies of a mail that are sent while the store is locked, by recipient. */
    private static final class Unattended {
        final Set<String> running = new HashSet<>();
        final Map<String, Result> done = new HashMap<>();
    }

    /**
     * Stops sending a mail to those it was not sent to yet; they count as
     * failed, for the reason {@code cancelled}, and it can be sent again. What
     * is out already is not called back ({@link Sending#cancel}). Does nothing
     * if the mail is not being sent.
     */
    public synchronized void cancel(String id) {
        folders();
        Outgoing o = outgoing.get(hexId(id));
        if (o == null) {
            return;
        }
        for (Map<String, Object> r : Folders.recipients(o.rec)) {
            Sending s = "sending".equals(r.get("status")) ? sendings.remove(copy(id, (String) r.get("address"))) : null;
            if (s != null) {
                s.cancel();
                o.running--;
            }
            if (s != null || "waiting".equals(r.get("status"))) {
                failed(r, "cancelled");
            }
        }
        over(o);
    }

    /** A sent mail that is not done with; its fields are used under the client's lock. */
    private static final class Outgoing {
        final String id;
        final Folders folders;
        /** The record; nothing else changes it while this is in {@link TegamiClient#outgoing}. */
        final Map<String, Object> rec;
        final Identity from;
        final byte[] message;
        /** How many copies are being sent. */
        int running;
        /** When {@link TegamiClient#pump} is called next, or 0. */
        long timer;

        Outgoing(String id, Folders folders, Map<String, Object> rec, Identity from, byte[] message) {
            this.id = id;
            this.folders = folders;
            this.rec = rec;
            this.from = from;
            this.message = message;
        }

        boolean signed() {
            return Boolean.TRUE.equals(rec.get("signed"));
        }
    }

    /**
     * Begins to send the copies for {@code to}, recipients in the record of
     * {@code o}. If it does not fit the mailbox of one of them, nobody gets it.
     */
    private void dispatch(Outgoing o, List<Map<String, Object>> to) throws IOException {
        MailClient m = connectedMail();
        List<Address> addresses = new ArrayList<>();
        for (Map<String, Object> r : to) {
            addresses.add(recorded(r));
        }
        checkSize(m, o, addresses);
        synchronized (this) {
            if (folders != o.folders) {
                throw new ClientException(Reason.LOCKED, "locked");
            }
            for (Map<String, Object> r : to) {
                r.put("status", "waiting");
                r.remove("error");
            }
            schedule(o.rec, to);
            o.rec.put("time", scheduler.now());
            o.folders.putSent(o.id, o.rec);
            o.folders.setInOutbox(o.id, true);
            outgoing.put(o.id, o);
            pump(o);
        }
    }

    /** Says when waiting copies go out: now, but blind ones apart from each other and from the rest. */
    private void schedule(Map<String, Object> rec, List<Map<String, Object>> to) {
        long now = scheduler.now();
        if (rec.get("spread") instanceof Number n && n.longValue() > 60_000) {
            to.forEach(r -> r.put("due", now + Randoms.between(random, 60_000, n.longValue())));
            return;
        }
        boolean first = true;
        for (Map<String, Object> r : to) {
            r.put("due", first || !"bcc".equals(r.get("kind")) ? now : now + Randoms.between(random, 60_000, BCC_SPREAD_MS));
            first = false;
        }
    }

    /** Copies that were due while they could not be sent: they must not all go out at once now. */
    private void scheduleOverdue(Map<String, Object> rec) {
        List<Map<String, Object>> overdue = new ArrayList<>();
        for (Map<String, Object> r : Folders.recipients(rec)) {
            if ("waiting".equals(r.get("status")) && r.get("due") instanceof Number due && due.longValue() <= scheduler.now()) {
                overdue.add(r);
            }
        }
        if (rec.get("spread") instanceof Number) {
            // Those of tell() were to go out all day long, but a phone sleeps most of it, and a program may be open for half
            // an hour a day. New times within a day would be missed again, for ever: now it is one each quarter of an hour.
            java.util.Collections.shuffle(overdue, random);
            long from = scheduler.now();
            for (Map<String, Object> r : overdue) {
                r.put("due", from + Randoms.between(random, 60_000, BCC_SPREAD_MS));
                from += BCC_SPREAD_MS;
            }
            return;
        }
        schedule(rec, overdue);
    }

    /** @throws ClientException if it is of the form used until 0.3.0 */
    private static Address recorded(Map<String, Object> recipient) throws IOException {
        try {
            return Address.parse((String) recipient.get("address"));
        } catch (OldAddressException e) {
            throw new ClientException(Reason.OLD_ADDRESS, e.getMessage());
        } catch (InvalidAddressException e) {
            throw new IOException("bad record", e);
        }
    }

    private void checkSize(MailClient m, Outgoing o, Collection<Address> to) {
        try {
            m.checkSize(o.from, to, o.message, o.signed());
        } catch (MessageTooLargeException t) {
            if (t.allowed() == config.params().pubMaxFragments()) {
                throw new ClientException(Reason.TOO_LARGE_FIRST_MAIL, approxKib(t.allowed()),
                        !o.signed() ? "Too large for anonymous mail (" + t.needed() + " fragments, at most " + t.allowed()
                        + ", about " + approxKib(t.allowed()) + " KiB)."
                        : "Too large for a first mail to " + (to.size() == 1 ? "this address" : "one of these addresses")
                        + " (" + t.needed() + " fragments, at most "
                        + t.allowed() + ", about " + approxKib(t.allowed())
                        + " KiB). Once they have written to you with a signed mail, you can send up to "
                        + approxMib(config.params().maxFragments()) + " MiB."
                        + (to.size() == 1 ? "" : " It was sent to nobody."));
            }
            throw new ClientException(Reason.TOO_LARGE, approxKib(t.allowed()),
                    "Too large: " + t.needed() + " fragments, at most " + t.allowed()
                    + " (attachments up to about " + approxMib(t.allowed()) + " MiB).");
        }
    }

    /** Goes on with what waited when the store was locked or the program stopped. Called under this object's lock. */
    private void resumeOutbox() {
        try {
            for (String id : folders.outbox()) {
                Outgoing there = outgoing.get(id);
                if (there != null) {
                    pump(there); // taken back before there was a node
                    continue;
                }
                Map<String, Object> rec = folders.sent(id);
                if (rec == null || !(rec.get("message") instanceof String b64)) {
                    folders.setInOutbox(id, false);
                    continue;
                }
                interrupted(rec);
                scheduleOverdue(rec);
                Identity from = sender(rec);
                if (from == null && rec.get("from") != null) {
                    for (Map<String, Object> r : Folders.recipients(rec)) {
                        if ("waiting".equals(r.get("status"))) {
                            failed(r, "the identity it was sent from is gone");
                        }
                    }
                }
                Outgoing o = new Outgoing(id, folders, rec, from, Base64.getDecoder().decode(b64));
                outgoing.put(id, o);
                pump(o);
            }
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "cannot go on with mail that was to be sent", e);
        }
    }

    /** The identity a recorded mail is from, or {@code null} if it is anonymous or the identity is gone. */
    private Identity sender(Map<String, Object> rec) {
        for (Identity i : mail.identities()) {
            if (i.address().toString().equals(rec.get("from"))) {
                return i;
            }
        }
        return null;
    }

    /**
     * Records what came of the copies that were being sent when the store was
     * locked, and looks after those that still are. Called under this object's
     * lock, as soon as the store is open: whoever looks at the sent mail
     * before would find them interrupted.
     */
    private void takeBack() {
        for (Map.Entry<String, Unattended> e : unattended.entrySet()) {
            Unattended u = e.getValue();
            try {
                Map<String, Object> rec = folders.sent(e.getKey());
                if (rec == null || !(rec.get("message") instanceof String b64)) {
                    continue; // of another store
                }
                Outgoing o = new Outgoing(e.getKey(), folders, rec, sender(rec), Base64.getDecoder().decode(b64));
                for (Map<String, Object> r : Folders.recipients(rec)) {
                    Object to = r.get("address");
                    if (u.done.containsKey(to)) {
                        finished(o, r, u.done.get(to).sent(), u.done.get(to).error());
                    } else if (u.running.contains(to)) {
                        o.running++;
                    }
                }
                scheduleOverdue(rec);
                outgoing.put(o.id, o);
                save(o);
            } catch (IOException | RuntimeException x) {
                LOG.log(Level.WARNING, "cannot record what became of a mail that was being sent", x);
            }
        }
        unattended.clear();
    }

    /** Copies that were being sent when the program stopped: nobody knows whether they arrived. */
    private static boolean interrupted(Map<String, Object> rec) {
        boolean any = false;
        for (Map<String, Object> r : Folders.recipients(rec)) {
            if ("sending".equals(r.get("status"))) {
                failed(r, "interrupted");
                any = true;
            }
        }
        return any;
    }

    private static void failed(Map<String, Object> recipient, String why) {
        recipient.put("status", "failed");
        recipient.put("error", why);
        recipient.remove("due");
    }

    private static boolean allSent(Map<String, Object> rec) {
        return Folders.recipients(rec).stream().allMatch(r -> "sent".equals(r.get("status")));
    }

    /** Sends the copies that are due, a few at a time. Called under this object's lock. */
    private void pump(Outgoing o) {
        if (outgoing.get(o.id) != o || closed) {
            return; // locked or deleted meanwhile
        }
        if (!isConnected()) {
            return; // see connectedAgain()
        }
        MailClient m = mail;
        long now = scheduler.now();
        long next = Long.MAX_VALUE;
        boolean waiting = false;
        List<Map<String, Object>> start = new ArrayList<>();
        for (Map<String, Object> r : Folders.recipients(o.rec)) {
            if (!"waiting".equals(r.get("status"))) {
                continue;
            }
            long due = r.get("due") instanceof Number n ? n.longValue() : now;
            if (due > now) {
                next = Math.min(next, due);
            } else if (o.running + start.size() < (o.message.length > LARGE ? 1 : COPIES_AT_ONCE)) {
                r.put("status", "sending");
                r.remove("due");
                start.add(r);
                continue;
            }
            waiting = true;
        }
        if (o.running == 0 && start.isEmpty() && !waiting) {
            over(o);
            return;
        }
        if (next != Long.MAX_VALUE && (o.timer <= now || next < o.timer)) {
            long at = next;
            o.timer = next;
            String id = o.id; // not o: see below
            scheduler.schedule(next - now, () -> {
                synchronized (this) {
                    Outgoing there = outgoing.get(id);
                    if (there == null) {
                        return; // locked, deleted or cancelled meanwhile
                    }
                    if (scheduler.now() - at > SLEPT_MS) {
                        scheduleOverdue(there.rec); // the computer slept, and others have come due meanwhile
                    }
                    pump(there);
                }
            });
        }
        if (start.isEmpty()) {
            return;
        }
        save(o);
        o.running += start.size();
        for (Map<String, Object> r : start) {
            String to = (String) r.get("address");
            Sending s = new Sending();
            sendings.put(copy(o.id, to), s);
            CompletableFuture<MailClient.SendResult> sending;
            try {
                sending = m.send(o.from, recorded(r), o.message, o.signed(), s);
            } catch (IOException | RuntimeException e) {
                sending = Futures.failed(e);
            }
            // not o itself: it has the text of the mail, which must not stay in memory when the store is locked
            String id = o.id;
            sending.whenComplete((v, e) -> done(id, to, s, v, e));
        }
    }

    /** Nothing of a mail is left to be sent. */
    private void over(Outgoing o) {
        outgoing.remove(o.id);
        if (allSent(o.rec)) {
            dropContentUnlessKept(o.rec, o.folders);
        }
        save(o);
        try {
            o.folders.setInOutbox(o.id, false);
        } catch (IOException e) {
            LOG.log(Level.WARNING, "cannot update the outbox", e);
        }
    }

    private static String copy(String id, String to) {
        return id + " " + to;
    }

    /** A copy was sent, or could not be. */
    private synchronized void done(String id, String to, Sending s, MailClient.SendResult v, Throwable e) {
        if (!sendings.remove(copy(id, to), s)) {
            return; // cancelled, and perhaps being sent again already
        }
        Outgoing o = outgoing.get(id);
        if (o == null) {
            Unattended u = unattended.get(id); // null if its record was deleted, or the program is stopping
            if (u != null && u.running.remove(to)) {
                u.done.put(to, new Result(v, e));
            }
            return;
        }
        for (Map<String, Object> r : Folders.recipients(o.rec)) {
            if (to.equals(r.get("address")) && "sending".equals(r.get("status"))) {
                o.running--;
                finished(o, r, v, e);
                save(o);
                pump(o);
                return;
            }
        }
    }

    private void save(Outgoing o) {
        try {
            o.folders.putSent(o.id, o.rec);
        } catch (IOException e) {
            LOG.log(Level.WARNING, "cannot update sent mail " + o.id, e);
        }
    }

    /**
     * About how much of an already compressed attachment fits in
     * {@code fragments}. Base64 adds a third and Deflate takes most of it
     * back: the 18 MiB Measure run carried 6.5 KiB of attachment in each
     * 6,970-byte fragment, about 95 %; this says 90 %.
     */
    private long approxKib(int fragments) {
        return (long) fragments * config.params().fragmentSize() * 9 / 10 / 1024;
    }

    private long approxMib(int fragments) {
        return approxKib(fragments) / 1024;
    }

    /** Records what came of one copy. */
    private void finished(Outgoing o, Map<String, Object> recipient, MailClient.SendResult r, Throwable e) {
        if (e != null) {
            Throwable c = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
            // the reason names the recipient: it is for the store, not for the log
            LOG.log(Level.WARNING, "sending " + o.id + " failed (" + c.getClass().getSimpleName() + ")");
            failed(recipient, c.getMessage());
            return;
        }
        recipient.put("status", "sent");
        recipient.put("fragments", r.fragments());
        recipient.put("privateMailbox", r.privateMailbox());
        if (confirmDelivery && !r.keys().isEmpty()) {
            // what the sender needs to ask for deletion records later (spec 9.8)
            recipient.put("confirmKeys", hex(r.keys()));
            recipient.put("confirmDvs", hex(r.dvs()));
        }
    }

    private static List<String> hex(List<Bytes32> all) {
        List<String> out = new ArrayList<>();
        for (Bytes32 b : all) {
            out.add(b.toHex());
        }
        return out;
    }

    /** Removes the content of a sent mail if the settings say not to keep it; keeps it if they cannot be read. */
    private static void dropContentUnlessKept(Map<String, Object> rec, Folders f) {
        try {
            if (!f.keepSentContent()) {
                rec.remove("message");
            }
        } catch (IOException ex) {
            LOG.log(Level.WARNING, "cannot read the settings", ex);
        }
    }

    /** The record as it is now, or {@code null}. */
    private synchronized Map<String, Object> record(Folders f, String id) throws IOException {
        Outgoing o = outgoing.get(id);
        return o != null && o.folders == f ? o.rec : f.sent(id);
    }

    /** Sent mail, newest first. Records left "sending" by a stop become "failed". */
    public List<SentMail> sent() throws IOException {
        Folders f = folders();
        List<SentMail> out = new ArrayList<>();
        for (String id : f.sentIds()) {
            synchronized (this) { // a copy that is done writes the record under this lock
                Map<String, Object> rec = record(f, id);
                if (rec == null) {
                    continue;
                }
                if (!outgoing.containsKey(id) && interrupted(rec)) {
                    f.putSent(id, rec);
                }
                out.add(sentMail(id, rec));
            }
        }
        out.sort(Comparator.comparingLong(SentMail::time).reversed());
        return out;
    }

    /** One sent mail. */
    public synchronized SentMail sent(String id) throws IOException {
        return sentMail(id, sentRecord(id));
    }

    /** A sent mail as it was sent, or {@code null} if its content was not kept. */
    public byte[] sentContent(String id) throws IOException {
        return sentRecord(id).get("message") instanceof String b64 ? Base64.getDecoder().decode(b64) : null;
    }

    /** Deletes the record of a sent mail. Copies on their way go on; those that wait are not sent. */
    public synchronized void deleteSent(String id) throws IOException {
        Folders f = folders();
        f.deleteSent(hexId(id));
        outgoing.remove(id);
        f.setInOutbox(id, false);
    }

    private Map<String, Object> sentRecord(String id) throws IOException {
        Map<String, Object> rec = record(folders(), hexId(id));
        if (rec == null) {
            throw new ClientException(Reason.NO_SUCH_MESSAGE, "no such sent mail");
        }
        return rec;
    }

    private static String hexId(String id) {
        if (id == null || !id.matches("[0-9a-f]{32}")) {
            throw new ClientException(Reason.BAD_ID, "bad id");
        }
        return id;
    }

    private SentMail sentMail(String id, Map<String, Object> r) {
        List<SentMail.Recipient> to = new ArrayList<>();
        for (Map<String, Object> m : Folders.recipients(r)) {
            Sending s = "sending".equals(m.get("status")) ? sendings.get(copy(id, (String) m.get("address"))) : null;
            to.add(new SentMail.Recipient((String) m.get("address"),
                    SentMail.Kind.valueOf(((String) m.get("kind")).toUpperCase(Locale.ROOT)),
                    SentMail.State.valueOf(((String) m.get("status")).toUpperCase(Locale.ROOT)),
                    m.get("due") instanceof Number d ? d.longValue() : null, (String) m.get("error"),
                    m.get("fragments") instanceof Number n ? n.intValue() : null,
                    m.get("privateMailbox") instanceof Boolean b ? b : null,
                    m.get("confirmKeys") instanceof List<?>,
                    s == null || s.total() == 0 ? null : new SentMail.Progress(s.stored(), s.total()),
                    m.get("delivered") instanceof Number d ? d.longValue() : null));
        }
        return new SentMail(id, (String) r.get("from"), (String) r.get("via"), (String) r.get("subject"),
                Boolean.TRUE.equals(r.get("signed")), ((Number) r.get("time")).longValue(), List.copyOf(to),
                r.get("message") != null);
    }

    @Override
    public void close() {
        Node n;
        I2cpTransport c;
        Thread s;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            LOG.log(Level.INFO, "stopping");
            try {
                lock();
            } catch (RuntimeException | LinkageError e) {
                // the node below must be closed whatever happens here
                LOG.log(Level.WARNING, "error closing the mail store", e);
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
        // a plugin closes our class loader next; let the start thread finish first
        if (s != null && s != Thread.currentThread()) {
            try {
                s.join(STOP_WAIT_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        LOG.log(Level.INFO, "stopped" + (n != null ? ", I2CP session closed" : ""));
    }
}
