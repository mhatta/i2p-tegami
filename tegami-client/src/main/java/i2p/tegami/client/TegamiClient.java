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
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import i2p.tegami.client.ClientException.Reason;
import i2p.tegami.core.Identity;
import i2p.tegami.core.LocalStore;
import i2p.tegami.core.MailClient;
import i2p.tegami.core.MailException;
import i2p.tegami.core.MessageTooLargeException;
import i2p.tegami.core.ReceivedMessage;
import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.InvalidAddressException;
import i2p.tegami.crypto.PrivateFile;
import i2p.tegami.crypto.store.MasterKey;
import i2p.tegami.crypto.store.PasswordIncorrectException;
import i2p.tegami.dht.MailNetwork;
import i2p.tegami.dht.Node;
import i2p.tegami.dht.RelayedNetwork;
import i2p.tegami.dht.Relays;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.Protocol;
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
    static final long RETRY_START_MS = 60_000;
    /** How often to look for peers before the upkeep starts. */
    static final long PEERS_WAIT_MS = 5_000;
    /** How often to look for peers before publishing a new identity's bundle. */
    static final long PUBLISH_WAIT_MS = 30_000;
    /** How long close() waits for the start thread, so that a plugin's class loader outlives it. */
    static final long STOP_WAIT_MS = 10_000;
    /** How often the idle time is looked at. */
    static final long IDLE_CHECK_MS = 60_000;
    /** Default of the auto-lock setting, in minutes; 0 never locks. */
    public static final int AUTO_LOCK_DEFAULT_MINUTES = 30;
    /** How long a received mail may stay in the DHT before it is deleted, at random up to this (spec 9.8). */
    static final Duration DELETION_DELAY = Duration.ofHours(6);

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
    /** Sent records whose send is still running. */
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private volatile RelayMode relayMode = RelayMode.AUTO;
    private volatile boolean confirmDelivery;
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
     * that fails, it is tried again every minute. Call it once.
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
        if (nodeState == Status.NodeState.FAILED) {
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
        return new Status(nodeState, nodeError, node == null ? null : node.destination().b32(),
                node == null ? 0 : node.dht().routingTable().size(), initialized(), store != null && !screenLocked,
                store != null && screenLocked, mail != null && node != null && !screenLocked, hasPassword(),
                !checking.isDone(), checkIncomplete, new Status.RelayStatus(relayMode, node == null ? 0 : node.relays().known(),
                        Relays.Settings.DEFAULT.needed(), network != null && network.relayed(),
                        node != null && node.dht().relaying()));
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
        if (initialized()) {
            throw new ClientException(Reason.ALREADY_SET_UP, "a store exists already; unlock it");
        }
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
        if (initialized()) {
            throw new ClientException(Reason.ALREADY_SET_UP, "a store exists already; unlock it");
        }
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

    /** The mail client reads saved mail without the node; the rest waits for {@link #startUpkeep}. */
    private void startMail() {
        if (store == null || mail != null || closed) {
            return;
        }
        try {
            mail = new MailClient(new LateNetwork(this::network), scheduler, store, config.mail(), config.params(), random);
            applyPrivacySettings();
            startUpkeep();
        } catch (IOException | MailException e) {
            LOG.log(Level.SEVERE, "cannot start the mail client", e);
            mail = null;
        }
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
        if (m == null || node == null) {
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

    /** Closes the store: no mail is fetched until it is opened again, and the key is gone from memory. */
    public synchronized void lock() {
        if (mail != null) {
            mail.close();
            mail = null;
        }
        if (store != null) {
            store.close();
            store = null;
        }
        folders = null;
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
        if (node == null) {
            throw new ClientException(Reason.NOT_CONNECTED, "not connected to I2P yet");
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
                    if (rec != null && "sent".equals(rec.get("status")) && rec.remove("message") != null) {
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
        String a = address(address).toString();
        folders().putContact(name.isBlank() ? a.substring(0, 12) : name.strip(), a);
    }

    public void deleteContact(String address) throws IOException {
        folders().deleteContact(address);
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
            if (closed || mail != m) {
                return;
            }
            if (node == null || node.dht().routingTable().size() == 0) {
                scheduler.schedule(PUBLISH_WAIT_MS, () -> publish(m, id));
                return;
            }
        }
        m.publishBundle(id).whenComplete((v, e) -> {
            if (e != null) {
                LOG.log(Level.WARNING, "could not publish the key bundle of " + id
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
            for (String sid : inFlight) {
                Map<String, Object> rec = f.sent(sid);
                if (rec != null && id.address().toString().equals(rec.get("from"))) {
                    throw new ClientException(Reason.BUSY, "a mail from this identity is still being sent");
                }
            }
            m.deleteIdentity(id);
            summaries.keySet().removeIf(k -> k.startsWith(prefix));
        }
        for (String k : f.seen()) {
            if (k.startsWith(prefix)) {
                f.setSeen(k, false);
            }
        }
    }

    // ---- received mail

    /** The messages of an identity, newest first. */
    public List<MessageSummary> messages(String address) throws IOException {
        Identity id = identity(address);
        MailClient m = mail();
        Set<String> seen = folders().seen();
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
                        p.subject(), p.date(), r.received(), p.attachments().size(), r.message().length, false);
                synchronized (this) {
                    summaries.put(key, s);
                }
            }
            out.add(new MessageSummary(s.id(), s.from(), s.signer(), s.subject(), s.date(), s.received(),
                    s.attachments(), s.size(), seen.contains(key)));
        }
        out.sort(Comparator.comparingLong(MessageSummary::received).reversed());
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

    /** Deletes a message from this device; the network was told to delete it when it was received. */
    public void deleteMessage(String address, String msid) throws IOException {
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
     * and a second poll would fetch the same packets again. Works while the
     * screen is locked.
     *
     * @return completes when every mailbox was read, or could not be read
     *     twice: then {@link Status#checkIncomplete} says so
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
        MailClient m = connected(mailBehindTheScreen());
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

    /** How many received messages were not opened yet, for a notification; also while the screen is locked. */
    public int unseen() throws IOException {
        MailClient m;
        Folders f;
        synchronized (this) {
            m = mailBehindTheScreen();
            f = folders;
        }
        Set<String> seen = f.seen();
        int n = 0;
        for (Identity id : m.identities()) {
            for (Bytes32 msid : m.messageIds(id)) {
                if (!seen.contains(key(id, msid))) {
                    n++;
                }
            }
        }
        return n;
    }

    /** Whether a mail is being sent; also while the screen is locked. */
    public synchronized boolean sending() {
        return !inFlight.isEmpty();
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
                if (rec == null || !(rec.get("confirmKeys") instanceof List<?> keys) || rec.containsKey("delivered")
                        || !(rec.get("time") instanceof Number t)
                        || now - t.longValue() > Protocol.RETENTION.toMillis()) {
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
                            LOG.log(Level.WARNING, "cannot record a delivery", e);
                        }
                    }
                });
            }
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "cannot check deliveries", e);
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
        Identity from = fromAddress == null ? null : identity(fromAddress);
        Address rcpt = address(to);
        if (signed && from == null) {
            throw new ClientException(Reason.ANONYMOUS_SIGNED, "anonymous mail cannot be signed");
        }
        byte[] message = Mime.compose(from == null ? null : from.name(),
                from == null ? null : from.address() + "@" + Address.MAIL_DOMAIN,
                rcpt + "@" + Address.MAIL_DOMAIN, subject, text, attachments, scheduler.now(), random);
        return send(from, null, rcpt, message, subject, signed);
    }

    /**
     * Sends a message composed elsewhere, such as one a mail program gave over
     * SMTP, to one recipient.
     *
     * @param fromAddress the identity, or {@code null} for anonymous mail
     * @param via the identity whose account it was sent through, or {@code null}
     */
    public String sendMessage(String fromAddress, String via, String to, byte[] message, String subject,
            boolean signed) throws IOException {
        Identity from = fromAddress == null ? null : identity(fromAddress);
        return send(from, via, address(to), message, subject, signed && from != null);
    }

    private static Address address(String a) {
        try {
            return Address.parseMailAddress(a);
        } catch (InvalidAddressException e) {
            throw new ClientException(Reason.BAD_ADDRESS, "bad address: " + e.getMessage());
        }
    }

    private String send(Identity from, String via, Address rcpt, byte[] message, String subject, boolean signed)
            throws IOException {
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("from", from == null ? null : from.address().toString());
        if (via != null) {
            rec.put("via", via);
        }
        rec.put("to", rcpt.toString());
        rec.put("subject", subject);
        rec.put("signed", signed);
        rec.put("message", Base64.getEncoder().encodeToString(message));
        byte[] id = new byte[16];
        random.nextBytes(id);
        return dispatch(Bytes.toHex(id), from, rcpt, message, signed, rec);
    }

    /** Sends a recorded mail again. */
    public String retry(String id) throws IOException {
        Map<String, Object> rec = folders().sent(sentId(id));
        if (rec == null) {
            throw new ClientException(Reason.NO_SUCH_MESSAGE, "no such sent mail");
        }
        if ("sending".equals(rec.get("status"))) {
            throw new ClientException(Reason.BUSY, "still sending");
        }
        String fromAddress = (String) rec.get("from");
        Identity from = fromAddress == null ? null : identity(fromAddress);
        Address rcpt;
        try {
            rcpt = Address.parse((String) rec.get("to"));
        } catch (InvalidAddressException e) {
            throw new IOException("bad record", e);
        }
        if (!(rec.get("message") instanceof String b64)) {
            throw new ClientException(Reason.CONTENT_NOT_KEPT, "the content of this mail was not kept");
        }
        byte[] message = Base64.getDecoder().decode(b64);
        return dispatch(id, from, rcpt, message, Boolean.TRUE.equals(rec.get("signed")), rec);
    }

    private String dispatch(String id, Identity from, Address rcpt, byte[] message, boolean signed,
            Map<String, Object> rec) throws IOException {
        MailClient m = connectedMail();
        Folders f = folders();
        CompletableFuture<MailClient.SendResult> sending;
        synchronized (this) {
            sending = m.send(from, rcpt, message, signed);
            if (sending.isCompletedExceptionally()) {
                refuseAtOnce(sending, signed);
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
    private void refuseAtOnce(CompletableFuture<MailClient.SendResult> sending, boolean signed) {
        Throwable c;
        try {
            sending.join();
            return;
        } catch (CompletionException e) {
            c = e.getCause() == null ? e : e.getCause();
        }
        if (c instanceof MessageTooLargeException t) {
            if (t.allowed() == config.params().pubMaxFragments()) {
                throw new ClientException(Reason.TOO_LARGE_FIRST_MAIL, approxKib(t.allowed()),
                        !signed ? "Too large for anonymous mail (" + t.needed() + " fragments, at most " + t.allowed()
                        + ", about " + approxKib(t.allowed()) + " KiB)."
                        : "Too large for a first mail to this address (" + t.needed() + " fragments, at most "
                        + t.allowed() + ", about " + approxKib(t.allowed())
                        + " KiB). Once they have written to you with a signed mail, you can send up to "
                        + approxMib(config.params().maxFragments()) + " MiB.");
            }
            throw new ClientException(Reason.TOO_LARGE, approxKib(t.allowed()),
                    "Too large: " + t.needed() + " fragments, at most " + t.allowed()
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
        return (long) fragments * config.params().fragmentSize() * 9 / 10 / 1024;
    }

    private long approxMib(int fragments) {
        return approxKib(fragments) / 1024;
    }

    /** Records the outcome of a send; called under this object's lock. */
    private void finished(String id, Map<String, Object> rec, Folders f, MailClient.SendResult r, Throwable e) {
        if (folders != f) {
            return; // locked meanwhile; the record stays "sending" and is fixed at the next unlock
        }
        rec.put("status", e == null ? "sent" : "failed");
        if (e != null) {
            Throwable c = e instanceof CompletionException && e.getCause() != null
                    ? e.getCause() : e;
            LOG.log(Level.WARNING, "sending " + id + " failed: " + c.getMessage());
            rec.put("error", c.getMessage());
        } else {
            rec.put("fragments", r.fragments());
            rec.put("privateMailbox", r.privateMailbox());
            if (confirmDelivery && !r.keys().isEmpty()) {
                // what the sender needs to ask for deletion records later (spec 9.8)
                rec.put("confirmKeys", hex(r.keys()));
                rec.put("confirmDvs", hex(r.dvs()));
            }
            dropContentUnlessKept(rec, f);
        }
        try {
            f.putSent(id, rec);
        } catch (IOException ex) {
            LOG.log(Level.WARNING, "cannot update sent mail " + id, ex);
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

    /** Sent mail, newest first. Records left "sending" by a stop become "failed". */
    public List<SentMail> sent() throws IOException {
        Folders f = folders();
        List<SentMail> out = new ArrayList<>();
        for (String id : f.sentIds()) {
            synchronized (this) { // see dispatch: a send that finishes writes its record under this lock
                Map<String, Object> rec = f.sent(id);
                if (rec == null) {
                    continue;
                }
                if ("sending".equals(rec.get("status")) && !inFlight.contains(id)) {
                    rec.put("status", "failed");
                    rec.put("error", "interrupted");
                    f.putSent(id, rec);
                }
                out.add(sentMail(id, rec));
            }
        }
        out.sort(Comparator.comparingLong(SentMail::time).reversed());
        return out;
    }

    /** One sent mail. */
    public SentMail sent(String id) throws IOException {
        return sentMail(id, sentRecord(id));
    }

    /** A sent mail as it was sent, or {@code null} if its content was not kept. */
    public byte[] sentContent(String id) throws IOException {
        return sentRecord(id).get("message") instanceof String b64 ? Base64.getDecoder().decode(b64) : null;
    }

    /** Deletes the record of a sent mail; the mail itself is on its way. */
    public void deleteSent(String id) throws IOException {
        folders().deleteSent(sentId(id));
    }

    private Map<String, Object> sentRecord(String id) throws IOException {
        Map<String, Object> rec = folders().sent(sentId(id));
        if (rec == null) {
            throw new ClientException(Reason.NO_SUCH_MESSAGE, "no such sent mail");
        }
        return rec;
    }

    private static String sentId(String id) {
        if (id == null || !id.matches("[0-9a-f]{32}")) {
            throw new ClientException(Reason.BAD_ID, "bad id");
        }
        return id;
    }

    private static SentMail sentMail(String id, Map<String, Object> r) {
        return new SentMail(id, (String) r.get("from"), (String) r.get("via"), (String) r.get("to"),
                (String) r.get("subject"), Boolean.TRUE.equals(r.get("signed")), ((Number) r.get("time")).longValue(),
                SentMail.State.valueOf(((String) r.get("status")).toUpperCase(Locale.ROOT)), (String) r.get("error"),
                r.get("fragments") instanceof Number n ? n.intValue() : null,
                r.get("privateMailbox") instanceof Boolean b ? b : null,
                r.get("confirmKeys") instanceof List<?>,
                r.get("delivered") instanceof Number d ? d.longValue() : null, r.get("message") != null);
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
