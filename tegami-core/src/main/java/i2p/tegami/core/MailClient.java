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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.DecryptionException;
import i2p.tegami.crypto.ReserveCopy;
import i2p.tegami.crypto.ReserveKey;
import i2p.tegami.dht.DhtNode;
import i2p.tegami.dht.MailNetwork;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.InvalidPacketException;
import i2p.tegami.protocol.Mailboxes;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.ProofOfWork;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.comm.IndexDeleteRequest;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.Fragment;
import i2p.tegami.protocol.data.IndexCursor;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.MailHeader;
import i2p.tegami.protocol.data.Succession;
import i2p.tegami.protocol.data.SuccessionPart;
import i2p.tegami.transport.Futures;
import i2p.tegami.transport.Scheduler;

/**
 * The mail layer (spec 9): identities, sending, receiving and deleting, on
 * top of a {@link DhtNode}, with all state in a {@link LocalStore}.
 *
 * <p><b>Sending</b> (9.2): the recipient's key bundle is taken from the
 * contact if it is valid and at most a day old, otherwise fetched and
 * verified. The headers are cut down (7.6), the message is compressed,
 * split and sealed, and each Email packet and its Index entry are stored,
 * each with retries at growing intervals. Mail goes to the recipient's
 * private mailbox if they gave us one recently, otherwise to the public one
 * with the proof of work their bundle asks for. A signed mail offers the
 * recipient a private mailbox for replies (PAIR). An unsigned mail is
 * anonymous: it always goes to the public mailbox, since a private one
 * belongs to a single correspondent and would tell who is writing.
 *
 * <p><b>Receiving</b> (9.4): for the public mailbox and each private one
 * still watched, every epoch from the last one read (but at least the
 * previous day) to tomorrow is read. Entries below the bundle's proof of
 * work are ignored in the public mailbox. Each Email packet is tried with
 * the identity's keys; one that does not open is left alone.
 * A fragment that opens is saved, and then the packet and its entry are
 * deleted from the DHT (9.5). When all fragments of a message are there it
 * is checked, put together and saved.
 *
 * <p><b>Maintenance</b>: every hour, encryption keys are rotated and old ones
 * erased; the bundle is published again after rotation and every 24 hours
 * (9.7).
 *
 * <p>Results are futures completed on the scheduler's threads.
 */
public final class MailClient implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(MailClient.class.getName());
    /** The fragments being stored, and those being fetched; the messenger keeps each peer within its rate. */
    private final Lanes storing = new Lanes();
    private final Lanes fetchLanes = new Lanes();

    /**
     * How long an Index entry's Email packet is looked for after it was first
     * not found, by this client's own clock: the entry's {@code TIME} comes
     * from a storage node. The sender stores the packet before the entry, so
     * one missing past this is junk (or lost), and the entry is passed over.
     */
    static final long MISSING_GRACE_MILLIS = 86_400_000L;
    /** How long an Email packet named in a private mailbox is looked for at every poll. */
    static final long SOON_MILLIS = 3_600_000L;
    /** So often it is looked for at each reading, however soon they follow each other; then at each poll. */
    private static final int QUICK_TRIES = 5;
    private static final long SOON_AGAIN_MILLIS = 100_000L;

    /**
     * The most proof of work a sender does for one fragment, in bits: about
     * a second. A bundle can ask for up to 255, which would keep the node
     * busy for hours; mail to one that asks for more is refused.
     */
    public static final int MAX_POW = 20;

    private final MailNetwork dht;
    private final Scheduler scheduler;
    private final LocalStore store;
    private final MailConfig config;
    private final ProtocolParams params;
    private final SecureRandom random;
    private final MailState state;
    private final Map<String, Scheduler.Cancellable> timers = new HashMap<>();
    private volatile boolean closed;
    private boolean offersPrivateMailbox = true;
    private volatile java.util.function.BiPredicate<Identity, Address> unwanted = (id, signer) -> false;
    /** Index entries whose Email packet was not found, by KEY; not kept over a restart. */
    private final Map<Wanted, Missing> missing = new java.util.LinkedHashMap<>();
    static final int MAX_MISSING = 20_000;

    /**
     * An Email packet that one identity looks for. What another identity has
     * looked for must not change that: whoever puts one key into the
     * mailboxes of two addresses could see from the requests that both are
     * read by one client.
     */
    private record Wanted(Address by, Bytes32 key) {
    }

    /** When an Email packet was first looked for in vain, how often, and when to look again. */
    private record Missing(long since, int tries, long next) {
    }

    /**
     * A sent mail: its MSID, how many fragments, whether it went to a private
     * mailbox, and each fragment's KEY and DV, with which the sender can see
     * whether the recipient has deleted it, that is, received it (spec 9.8).
     */
    public record SendResult(Bytes32 msid, int fragments, boolean privateMailbox, List<Bytes32> keys,
            List<Bytes32> dvs) {
        public SendResult(Bytes32 msid, int fragments, boolean privateMailbox) {
            this(msid, fragments, privateMailbox, List.of(), List.of());
        }
    }

    public MailClient(MailNetwork dht, Scheduler scheduler, LocalStore store, MailConfig config, ProtocolParams params,
            SecureRandom random) throws IOException, MailException {
        this.dht = dht;
        this.scheduler = scheduler;
        this.store = store;
        this.config = config;
        this.params = params;
        this.random = random;
        try {
            this.state = MailState.decode(store.read(LocalStore.STATE), random);
            if (state.converted) {
                // parts of mail to the old addresses: the rest cannot come any more
                for (String n : store.list("pending")) {
                    store.delete(n);
                }
                save(); // before anybody learns the new addresses
            }
        } catch (DecryptionException | MalformedPacketException e) {
            throw new MailException("cannot read the mail state", e);
        }
    }

    private void save() {
        if (closed) {
            // the state is empty by now; and what still runs must not write to a store that is locked
            throw new IllegalStateException("the mail client is closed");
        }
        try {
            store.write(LocalStore.STATE, state.encode());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---- identities

    /** Makes a new identity; publish its bundle with {@link #publishBundle}. */
    public synchronized Identity createIdentity(String name) {
        Identity id = Identity.create(name, config.bundlePow(), config, scheduler.now(), random);
        state.accounts.add(new MailState.Account(id));
        save();
        return id;
    }

    public synchronized List<Identity> identities() {
        List<Identity> out = new ArrayList<>();
        for (MailState.Account a : state.accounts) {
            out.add(a.identity);
        }
        return out;
    }

    /** Gives an identity another name; it only shows locally and in the From of mail sent later. */
    public synchronized void renameIdentity(Identity id, String name) {
        account(id).identity.setName(name);
        save();
    }

    /**
     * Deletes an identity from this device: its keys, its contacts and
     * mailbox state, and its received mail. Its key bundle stays in the DHT
     * until it expires (spec 5: v1 cannot revoke one), so mail may still be
     * sent to it until then, which nobody can read. Not to be called while
     * mail of this identity is being sent or fetched.
     */
    public synchronized void deleteIdentity(Identity id) throws IOException {
        MailState.Account a = account(id);
        state.accounts.remove(a);
        elsewhere.remove(id.address());
        save();
        String owner = owner(id);
        for (String dir : List.of("mail", "pending")) {
            for (String n : store.list(dir)) {
                if (n.startsWith(dir + "/" + owner + "_")) {
                    store.delete(n);
                }
            }
        }
        a.identity.destroy();
    }

    private MailState.Account account(Identity id) {
        MailState.Account a = state.account(id.address());
        if (a == null) {
            throw new IllegalArgumentException("not an identity of this client: " + id);
        }
        return a;
    }

    /** What this identity knows about {@code address}, or {@code null}. */
    public synchronized Contact contact(Identity id, Address address) {
        return account(id).contacts.get(address);
    }

    /**
     * The copy of the reserve key to write down.
     *
     * @throws IllegalStateException if the reserve key is not here any more
     */
    public synchronized ReserveCopy reserveCopy(Identity id) {
        return account(id).identity.reserveCopy();
    }

    /** Whether {@code c} is a copy of the reserve key of {@code id}; if so, notes when that was seen. */
    public synchronized boolean checkReserveCopy(Identity id, ReserveCopy c) {
        Identity i = account(id).identity;
        if (!i.isCopy(c)) {
            return false;
        }
        i.setCopied(scheduler.now());
        save();
        return true;
    }

    /**
     * Erases the secret half of the reserve key from this store, for a user
     * who shows that they have a copy. From then on only the copy can replace
     * the signing key: so whoever steals the store cannot.
     *
     * @return whether {@code c} is a copy; if not, nothing is erased
     */
    public synchronized boolean forgetReserveKey(Identity id, ReserveCopy c) {
        if (!checkReserveCopy(id, c)) {
            return false;
        }
        account(id).identity.forgetReserveKey();
        save();
        return true;
    }

    /**
     * Replaces the signing key of {@code id}, for a user whose keys may have
     * been stolen, and all that a thief has with it: the encryption key, and the
     * secrets of the private mailboxes that correspondents were offered. The
     * address stays. Publish its bundle then. Takes some seconds on a phone.
     *
     * <p>What was sealed to the encryption key before can still be opened, by
     * the thief as well.
     *
     * @param copy the copy of the reserve key; {@code null} to use the one that is here
     * @return false if {@code copy} is that of another address; nothing is changed then
     * @throws IllegalStateException if the reserve key is not here, and there is no {@code copy}
     */
    public boolean replaceSigningKey(Identity id, ReserveCopy copy) {
        ReserveCopy c;
        Succession before;
        synchronized (this) {
            Identity i = account(id).identity;
            if (copy != null && !i.isCopy(copy)) {
                return false;
            }
            c = copy != null ? copy : i.reserveCopy();
            before = latest(i);
        }
        ReserveKey reserve = c.key();
        try {
            Identity.NewKey next = Identity.NewKey.create(c.keyHash(), reserve, before, scheduler.now(), random);
            synchronized (this) {
                MailState.Account a = account(id);
                long now = scheduler.now();
                a.identity.replaceSigningKey(next, config, now, random);
                if (copy != null) {
                    a.identity.setCopied(now);
                }
                for (Contact x : a.contacts.values()) {
                    x.retireMyPair(config, now);
                }
                elsewhere.remove(id.address());
                save();
            }
        } finally {
            reserve.destroy();
            if (copy == null) {
                c.destroy();
            }
        }
        return true;
    }

    /**
     * Makes an address again from the copy of its reserve key alone, with new
     * keys: publish its bundle then. Mail that was sent to the keys before
     * cannot be opened, and nothing is known of correspondents. The same address
     * must not go on being used elsewhere. Takes some seconds on a phone.
     *
     * @throws IllegalArgumentException if the address is here already: then its key can be replaced
     */
    public Identity recoverIdentity(String name, ReserveCopy copy) {
        ReserveKey reserve = copy.key();
        Address address = Address.of(copy.keyHash(), reserve.hash());
        synchronized (this) {
            checkNotHere(address);
        }
        Identity.NewKey key = Identity.NewKey.create(copy.keyHash(), reserve, null, scheduler.now(), random);
        synchronized (this) {
            checkNotHere(address);
            Identity id = Identity.recover(name, reserve, key, config.bundlePow(), config, scheduler.now(), random);
            state.accounts.add(new MailState.Account(id));
            save();
            return id;
        }
    }

    /**
     * Those {@code id} has sent signed mail to, as far as it is remembered. Others
     * must not get mail that names it without being asked for: the user may
     * have written to them anonymously.
     */
    public synchronized List<Address> correspondents(Identity id) {
        return account(id).contacts.values().stream().filter(Contact::hasOurMail).map(Contact::address).collect(Collectors.toList());
    }

    private void checkNotHere(Address a) {
        if (state.account(a) != null) {
            throw new IllegalArgumentException("the address is here already");
        }
    }

    /** Certificates for own addresses that are later than the one here, found where the bundles are. */
    private final Map<Address, Succession> elsewhere = new HashMap<>();

    /**
     * Whether another certificate for {@code id}, later than the one here, is
     * in the DHT: its key was replaced on another device, or this store
     * comes from a backup made before it was replaced. What is signed here does not
     * count then, until the key is replaced once more.
     */
    public synchronized boolean replacedElsewhere(Identity id) {
        return elsewhere.containsKey(id.address());
    }

    private Succession latest(Identity i) {
        Succession other = elsewhere.get(i.address());
        return other != null ? other : i.succession();
    }

    /**
     * Looks at what is there for the address of {@code id}: perhaps a later
     * certificate, see {@link #replacedElsewhere}.
     *
     * @param first whether the key of now was not published yet: then a bundle
     *     for a key that is lost, made after the backup that this store comes from, may
     *     stand in its way, and another key is made. Later on that is left alone, or
     *     two devices with the same store would go on for ever
     */
    private void lookElsewhere(Identity id, boolean first) {
        Bytes32 bkey = KeyBundle.bkey(id.address().hash());
        dht.retrieveBundle(bkey).thenCompose(o -> {
            if (first && o.isPresent()) {
                boolean again;
                synchronized (this) {
                    again = state.account(id.address()) != null && id.isHiddenBy(o.get());
                    if (again) {
                        id.renewFrom(o.get().from() + 1, config, random);
                        save();
                    }
                }
                if (again) {
                    publishAgain(id);
                }
            }
            Succession mine = id.succession();
            return !o.isPresent() || !o.get().isReplaced() || mine != null && mine.hash().equals(o.get().succession())
                    ? CompletableFuture.completedFuture(Optional.<Succession>empty())
                    : dht.retrieveSuccession(bkey, o.get().succession());
        }).thenAccept(o -> o.ifPresent(s -> {
            try {
                check(s, id.address());
            } catch (InvalidPacketException e) {
                return;
            }
            synchronized (this) {
                Succession known = latest(id);
                if (state.account(id.address()) != null && (known == null || s.since() > known.since())) {
                    elsewhere.put(id.address(), s);
                    LOG.log(Level.WARNING, "the signing key of an address was replaced on another device");
                }
            }
        })).exceptionally(e -> null); // the next publication looks again
    }

    private void publishAgain(Identity id) {
        publishBundle(id).exceptionally(e -> {
            LOG.log(Level.WARNING, "could not publish a key bundle", e);
            return null; // the next maintenance does
        });
    }

    /** The certificate that a signed mail of {@code from} has to bring along to {@code c}, or {@code null}. */
    private static Succession along(Identity from, Contact c) {
        Succession s = from.succession();
        return s != null && (c == null || c.needsCertificate(s.hash())) ? s : null;
    }

    /** Stores the certificate of a replaced signing key: storage nodes take the bundle only after it. */
    private CompletableFuture<Void> publishSuccession(Succession s) {
        if (s == null) {
            return CompletableFuture.completedFuture(null);
        }
        ProofOfWork work = config.powFloor() == 0 ? ProofOfWork.NONE
                : ProofOfWork.computeBundle(KeyBundle.bkey(s.address().hash()), s.since(), Protocol.BUNDLE_POW);
        List<CompletableFuture<Void>> fs = new ArrayList<>();
        for (SuccessionPart p : s.parts()) {
            fs.add(storeWithRetry(p.withWork(work), 0, () -> { }, () -> { }, new Sending()));
        }
        return CompletableFuture.allOf(fs.toArray(new CompletableFuture<?>[0]));
    }

    /** Stores this identity's current key bundle in the DHT (spec 9.7). */
    public CompletableFuture<Void> publishBundle(Identity id) {
        KeyBundle b;
        Succession s;
        synchronized (this) {
            if (closed) {
                return Futures.failed(new IllegalStateException("the mail client is closed")); // the keys are erased
            }
            b = id.bundle(random);
            s = id.succession();
        }
        lookElsewhere(id, id.published() == 0);
        return publishSuccession(s).thenCompose(x -> storeWithRetry(b.withWork(config.powFloor() == 0 ? 0 : Protocol.BUNDLE_POW), 0, () -> { }, () -> { },
                new Sending())).thenRun(() -> {
            synchronized (this) {
                id.published(b, scheduler.now());
                save();
            }
        });
    }

    /**
     * Changes how much work the identity asks of those who write to its
     * public mailbox, in bits: twice as much with each. Publish its bundle
     * then. Mail from senders who do not know of it yet still arrives for a
     * day or two.
     *
     * @throws IllegalArgumentException if it is less than the network wants or more than a sender does
     */
    public synchronized void changePow(Identity id, int bits) {
        if (bits < config.powFloor() || bits > MAX_POW) {
            throw new IllegalArgumentException("not an amount of work to ask for: " + bits);
        }
        Identity i = account(id).identity;
        if (i.pow() != bits) {
            i.changePow(bits, config, scheduler.now(), random);
            save();
        }
    }

    /**
     * Gives {@code id} a new encryption key, whose bundle is published by the
     * next {@link #maintain}, or {@link #publishBundle}: once after the store was
     * restored from a backup, or left alone while another copy of it was in
     * use. The key that senders have now may be known to that one only.
     *
     * <p>Its {@code FROM} is now, and everybody can read it. So this is not to be
     * done for several identities at the same time.
     */
    public synchronized void renewKey(Identity id) {
        account(id).identity.renew(config, scheduler.now(), random);
        save();
    }

    /**
     * Says which mail the user does not take: given the identity it is for,
     * and who signed it or {@code null}. Such mail is dropped once it is all
     * there; until then it is treated like any other, so that the sender and the
     * storage nodes see no difference. It is called under this object's lock.
     */
    public void setUnwanted(java.util.function.BiPredicate<Identity, Address> unwanted) {
        this.unwanted = unwanted;
    }

    /**
     * Whether signed mail offers its recipient a private mailbox (it does,
     * unless this is called). Each one offered is read for half a year, which
     * is too much for a program that answers whoever writes. Without it,
     * they go on writing to the public mailbox, and long mail is refused there.
     */
    public synchronized void setOffersPrivateMailbox(boolean offers) {
        this.offersPrivateMailbox = offers;
    }

    /**
     * Drops what is kept of a correspondent of {@code id}, except what cannot
     * be had again: the private mailbox that they were offered and may write
     * to, and that they replaced their key.
     */
    public synchronized void forget(Identity id, Address who) {
        Map<Address, Contact> contacts = account(id).contacts;
        Contact c = contacts.get(who);
        if (c == null) {
            return;
        }
        c.bundle = null;
        c.bundleFetched = 0;
        c.theirPair = null;
        if (c.outOfUse(config, scheduler.now())) {
            contacts.remove(who);
        }
        save();
    }

    // ---- sending

    /**
     * Whether a message fits the mailboxes of all it is for, before any of
     * them gets it: {@link #send} would refuse it to one after the others had it.
     *
     * @throws MessageTooLargeException if not, for the first that it does not fit
     */
    public void checkSize(Identity from, Collection<Address> to, byte[] message, boolean signed)
            throws MessageTooLargeException {
        int least = Integer.MAX_VALUE;
        boolean certificate = false;
        long now = scheduler.now();
        synchronized (this) {
            for (Address a : to) {
                Contact c = signed ? account(from).contacts.get(a) : null;
                certificate |= signed && along(from, c) != null;
                least = Math.min(least, c != null && c.usesPrivateMailbox(config, now) ? params.maxFragments()
                        : params.pubMaxFragments());
            }
        }
        byte[] filtered = HeaderFilter.outgoing(message, Bytes32.random(random), now, signed);
        long needed = MessageCodec.fragments(filtered, signed, signed && from.succession() != null, certificate, params,
                least);
        if (needed > least) {
            throw new MessageTooLargeException(needed, least);
        }
    }

    /**
     * Sends a mail.
     *
     * @param from the sending identity; {@code null} sends anonymously
     * @param signed whether to sign (needs {@code from}); an unsigned mail is anonymous
     * @param message an RFC 5322 message
     * @return completes exceptionally with a {@link MailException} if the
     *         recipient has no valid bundle, the mail is too large for the
     *         mailbox, or a store keeps failing
     */
    public CompletableFuture<SendResult> send(Identity from, Address to, byte[] message, boolean signed) {
        return send(from, to, message, signed, new Sending());
    }

    /**
     * As above, with something to follow it by and to stop it with; a mail
     * that was stopped fails.
     */
    public CompletableFuture<SendResult> send(Identity from, Address to, byte[] message, boolean signed,
            Sending sending) {
        if (signed && from == null) {
            throw new IllegalArgumentException("a signed mail needs an identity");
        }
        if (to.isOld()) {
            return Futures.failed(new MailException(to + " is an address of the old form; nothing can be sent to it"));
        }
        // The message is cut up before the key bundle is fetched: the cutting needs no bundle, and a
        // message too large for its mailbox (MessageTooLargeException) fails here, at once.
        List<Fragment> fragments;
        Bytes32 mbx;
        boolean priv;
        Bytes32 msid = Bytes32.random(random);
        long now = scheduler.now();
        long epoch = Protocol.epoch(now);
        Contact.Successor replaced;
        synchronized (this) {
            Contact c = signed ? account(from).contact(to) : null;
            priv = c != null && c.usesPrivateMailbox(config, now);
            replaced = c == null ? null : c.successor;
            mbx = priv ? Mailboxes.pair(c.theirPair, epoch) : Mailboxes.pub(Bytes32.of(to.hash()), epoch);
            Bytes32 pair = null;
            long pairFrom = 0;
            boolean offer = signed && offersPrivateMailbox;
            if (offer) {
                pair = c.myPair == null ? Bytes32.random(random) : c.myPair;
                pairFrom = c.myPair == null ? epoch : c.myPairFrom;
            }
            byte[] filtered = HeaderFilter.outgoing(message, msid, now, signed);
            try {
                fragments = MessageCodec.encode(filtered, msid, Bytes32.of(to.hash()),
                        signed ? from.signingKey() : null, signed ? from.reserveKey().hash() : null,
                        signed ? from.succession() : null, signed && along(from, c) != null, pair, pairFrom, params,
                        priv ? params.maxFragments() : params.pubMaxFragments(), random);
            } catch (MailException e) {
                return Futures.failed(e);
            }
            if (offer) {
                c.myPair = pair;
                c.myPairFrom = pairFrom;
                c.myPairGiven = now;
                save();
            }
        }
        int n = fragments.size(); // the fragments themselves must not stay in memory once they are sent
        sending.cut(n);
        boolean p = priv;
        List<Bytes32[]> sent = new ArrayList<>();
        return bundleFor(from, to).thenCompose(bundle -> {
            if (p && replacedSince(from, to, replaced)) {
                // whoever has the key before may read that private mailbox, and if all they had left was the copy
                // of the reserve key, they do not read it themselves
                return send(from, to, message, signed, sending);
            }
            int pow = p ? config.powFloor() : Math.max(bundle.pow(), config.powFloor());
            if (pow > Math.max(MAX_POW, config.powFloor())) {
                return Futures.failed(new MailException(to + " asks for more proof of work than this program does ("
                        + pow + " bits, at most " + MAX_POW + ")"));
            }
            // some fragments at a time: faster than one by one, without a burst
            List<CompletableFuture<Void>> stored = java.util.Collections.synchronizedList(new ArrayList<>());
            CompletableFuture<Void> gaveUp = new CompletableFuture<>();
            List<java.util.function.Supplier<CompletableFuture<Void>>> tasks = new ArrayList<>();
            for (Fragment f : fragments) {
                tasks.add(() -> {
                    if (sending.over()) {
                        return Futures.failed(over(sending));
                    }
                    CompletableFuture<Void> lane = new CompletableFuture<>();
                    CompletableFuture<Void> done = storeFragment(f, bundle, mbx, pow, sent, sending,
                            () -> lane.complete(null));
                    stored.add(done);
                    done.whenComplete((v, e) -> {
                        if (e != null) {
                            sending.fail();
                            gaveUp.completeExceptionally(e); // the first tells why; the others only stop
                        } else {
                            sending.storedOne();
                        }
                        lane.complete(null);
                    });
                    return lane;
                });
            }
            CompletableFuture<Void> all = storing.run(sending, tasks).thenCompose(v ->
                    CompletableFuture.allOf(stored.toArray(new CompletableFuture<?>[0])));
            all.whenComplete((v, e) -> {
                if (e != null) {
                    gaveUp.completeExceptionally(e);
                } else {
                    gaveUp.complete(null);
                }
            });
            return gaveUp.thenApply(v -> {
                List<Bytes32> keys = new ArrayList<>();
                List<Bytes32> dvs = new ArrayList<>();
                synchronized (sent) {
                    for (Bytes32[] kd : sent) {
                        keys.add(kd[0]);
                        dvs.add(kd[1]);
                    }
                }
                return new SendResult(msid, n, p, keys, dvs);
            });
        });
    }

    private synchronized boolean replacedSince(Identity from, Address to, Contact.Successor before) {
        Contact c = closed ? null : account(from).contacts.get(to);
        return c != null && !java.util.Objects.equals(before, c.successor);
    }

    /** @param later run when a try fails, and the next one is a while away: another fragment can go meanwhile */
    private CompletableFuture<Void> storeFragment(Fragment f, KeyBundle bundle, Bytes32 mbx, int pow,
            List<Bytes32[]> sent, Sending sending, Runnable later) {
        EmailPacket e = EmailPacket.seal(f, bundle.kemPublicKey(), params, random);
        synchronized (sent) {
            sent.add(new Bytes32[] {e.key(), e.dv()});
        }
        // The Index entry follows as soon as the packet is on its way: finding out whether it arrived takes
        // much longer. If the recipient sees the entry first, the next check finds the packet (spec 8.3).
        CompletableFuture<Void> taken = new CompletableFuture<>();
        CompletableFuture<Void> email = scheduler.compute(() -> e.withWork(config.powFloor()))
                .thenCompose(p -> storeWithRetry(p, 0, () -> taken.complete(null), later, sending));
        email.whenComplete((v, x) -> {
            if (x != null) {
                taken.completeExceptionally(x);
            }
        });
        CompletableFuture<Void> index = taken.thenCompose(v -> scheduler.compute(() -> IndexPacket.forStore(mbx,
                        e.key(), e.dv(), pow == 0 ? ProofOfWork.NONE : ProofOfWork.compute(mbx, e.key(), pow))))
                .thenCompose(entry -> storeWithRetry(entry, 0, () -> { }, later, sending));
        return CompletableFuture.allOf(email, index);
    }

    /** Stores a packet, retrying after {@code retryDelay}, then twice that, and so on (spec 9.2), but no longer than ten times. */
    private CompletableFuture<Void> storeWithRetry(DataPacket p, int attempt, Runnable taken, Runnable later,
            Sending sending) {
        return storeOnce(p, attempt, taken, sending).handle((r, err) -> {
            if (err != null) {
                Throwable c = err instanceof java.util.concurrent.CompletionException && err.getCause() != null
                        ? err.getCause() : err;
                return new DhtNode.StoreResult(DhtNode.keyOf(p), 0, 1, 0, Map.of(String.valueOf(c.getMessage()), 1));
            }
            return r;
        }).thenCompose(r -> {
            if (r.ok()) {
                storing.succeeded();
                return CompletableFuture.completedFuture(null);
            }
            if (sending.over()) {
                return Futures.failed(over(sending));
            }
            storing.failed();
            if (attempt + 1 >= config.storeAttempts()) {
                return Futures.failed(new MailException("store failed after "
                        + config.storeAttempts() + " attempts (last: " + r + ")"));
            }
            long wait = Math.min(10, 1L << Math.min(attempt, 10)) * config.retryDelay().toMillis();
            LOG.log(Level.WARNING, "storing " + p.getClass().getSimpleName() + " "
                    + r.key().toHex().substring(0, 12) + " failed (" + r + "); trying again in "
                    + wait / 1000 + " s");
            later.run();
            return delay(wait).thenCompose(v -> sending.over() ? Futures.failed(over(sending))
                    : storeWithRetry(p, attempt + 1, taken, later, sending));
        });
    }

    /** The first try is made in the lane of its fragment, any other waits for one. */
    private CompletableFuture<DhtNode.StoreResult> storeOnce(DataPacket p, int attempt, Runnable taken, Sending sending) {
        if (attempt == 0) {
            return dht.store(p, taken);
        }
        CompletableFuture<DhtNode.StoreResult> result = new CompletableFuture<>();
        storing.run(sending, List.of(() -> sending.over() ? Futures.failed(over(sending))
                : dht.store(p, taken).thenAccept(result::complete))).whenComplete((v, e) -> {
                    if (e != null) {
                        result.completeExceptionally(e);
                    }
                });
        return result;
    }

    private static MailException over(Sending sending) {
        return new MailException(sending.cancelled() ? "cancelled" : "another part could not be stored");
    }

    private CompletableFuture<Void> delay(long millis) {
        CompletableFuture<Void> f = new CompletableFuture<>();
        scheduler.schedule(millis, () -> f.complete(null));
        return f;
    }

    /**
     * The recipient's bundle: the one at hand if valid and fresh, else the one
     * the DHT returns, checked (spec 8.2). If the DHT has none, or only an
     * older one, the one at hand serves until it runs out: whoever holds the
     * nodes around the bundle's key could otherwise keep all from writing to
     * its owner.
     */
    /**
     * Fails if {@code b} is signed with a key that {@code to} has replaced, or
     * with a new one that no certificate is for (spec 3.4).
     */
    private CompletableFuture<KeyBundle> proven(Identity from, Address to, KeyBundle b) {
        synchronized (this) {
            Contact c = from == null || closed ? null : account(from).contacts.get(to);
            if (!b.isReplaced()) {
                return c != null && c.replacedKey()
                        ? Futures.failed(new MailException("the key bundle of " + to + " is of a key that was replaced"))
                        : CompletableFuture.completedFuture(b);
            }
            if (c != null && c.knows(b.succession(), b.signingKey())) {
                return CompletableFuture.completedFuture(b);
            }
        }
        return dht.retrieveSuccession(b.bkey(), b.succession()).thenApply(o -> {
            try {
                Succession s = o.orElseThrow(() -> new MailException("no certificate found for the new key of " + to));
                check(s, to);
                b.verifyWith(s);
                if (from != null) {
                    synchronized (this) {
                        if (!closed) {
                            if (!account(from).contact(to).learn(s, config, scheduler.now())) {
                                throw new MailException("the key bundle of " + to + " is of a key that was replaced");
                            }
                            save();
                        }
                    }
                }
                return b;
            } catch (InvalidPacketException e) {
                throw new CompletionException(new MailException("bad certificate for " + to, e));
            } catch (MailException e) {
                throw new CompletionException(e);
            }
        });
    }

    private CompletableFuture<KeyBundle> bundleFor(Identity from, Address to) {
        KeyBundle known;
        synchronized (this) {
            Contact c = from == null ? null : account(from).contacts.get(to);
            long now = scheduler.now();
            known = c != null && c.bundle != null && c.bundle.isUsableAt(now) ? c.bundle : null;
            if (known != null && now - c.bundleFetched <= config.bundleMaxAge().toMillis()) {
                return CompletableFuture.completedFuture(known);
            }
        }
        Bytes32 bkey = KeyBundle.bkey(to.hash());
        // once more if there is none, or none that counts: the mail would fail for good because of one node that
        // knew too little, or made up a bundle of a replaced key, which anybody can
        java.util.function.Supplier<CompletableFuture<Optional<KeyBundle>>> get = () -> dht.retrieveBundle(bkey).thenCompose(o ->
                o.isPresent() ? proven(from, to, o.get()).thenApply(Optional::of) : CompletableFuture.completedFuture(o));
        return get.get().handle((v, e) -> e == null && v.isPresent() ? CompletableFuture.completedFuture(v) : get.get())
                .thenCompose(f -> f).handle((found, err) -> {
            KeyBundle b;
            try {
                if (err != null) {
                    if (err.getCause() instanceof MailException m) {
                        throw m; // there is one, but it does not count
                    }
                    throw new MailException("no key bundle found for " + to, err);
                }
                b = found.orElseThrow(() -> new MailException("no key bundle found for " + to));
                try {
                    b.verifyFor(to);
                } catch (InvalidPacketException e) {
                    throw new MailException("bad key bundle for " + to, e);
                }
                if (!b.isUsableAt(scheduler.now())) {
                    throw new MailException("the key bundle of " + to + " is not valid now");
                }
            } catch (MailException e) {
                if (known != null && known.isUsableAt(scheduler.now())) {
                    LOG.log(Level.INFO, "the DHT returned no usable key bundle; using the one at hand");
                    return known;
                }
                throw new CompletionException(e);
            }
            if (known != null && java.util.Objects.equals(known.succession(), b.succession()) && known.supersedes(b)) {
                return known;
            }
            if (from != null) {
                synchronized (this) {
                    if (!closed) { // locked meanwhile: the mail goes on, and next time the bundle is fetched again
                        Contact c = account(from).contact(to);
                        c.bundle = b;
                        c.bundleFetched = scheduler.now();
                        save();
                    }
                }
            }
            return b;
        });
    }

    // ---- receiving

    /** Failures in a row after which a poll gives up: there seems to be no network. */
    static final int MAX_POLL_FAILURES = 3;

    /** A mailbox to read: its base ({@code AH} or {@code P}) and whether it is the public one. */
    private record Box(Bytes32 base, boolean pub, long fromEpoch) {
        Bytes32 at(long epoch) {
            return pub ? Mailboxes.pub(base, epoch) : Mailboxes.pair(base, epoch);
        }
    }

    /** Mailboxes read at a time, for all identities together. */
    static final int PARALLEL_MAILBOXES = 6;
    private int reading;
    private final java.util.ArrayDeque<Runnable> waitingToRead = new java.util.ArrayDeque<>();
    /** Email packets being fetched: two mailboxes of an identity, or two polls, may name the same one. */
    private final java.util.Set<Wanted> fetching = new java.util.HashSet<>();
    /** When all the days of a mailbox were last read, by its base; not kept over a restart. */
    private final Map<Bytes32, Long> readInFull = new HashMap<>();
    /** When all mailboxes of an identity were read the last time, by its address hash. */
    private final Map<Bytes32, Long> lastPoll = new HashMap<>();
    /** When all of a mailbox of one day was last read and nothing in it was missing, by its key; as above. */
    private final Map<Bytes32, Long> readToEnd = new HashMap<>();
    /** When a reading of a mailbox last left something for later. Readings can overlap. */
    private final Map<Bytes32, Long> leftOver = new HashMap<>();
    /** How often a quick poll reads the days before and after today, too. */
    static final long OTHER_DAYS_MILLIS = 3_600_000L;

    /** Runs {@code read} when fewer than {@link #PARALLEL_MAILBOXES} are being read. */
    private <T> CompletableFuture<T> inTurn(java.util.function.Supplier<CompletableFuture<T>> read) {
        CompletableFuture<T> result = new CompletableFuture<>();
        Runnable run = () -> {
            CompletableFuture<T> f;
            try {
                f = read.get();
            } catch (RuntimeException e) {
                f = Futures.failed(e);
            }
            f.whenComplete((v, e) -> {
                Runnable next;
                synchronized (waitingToRead) {
                    next = waitingToRead.poll();
                    if (next == null) {
                        reading--;
                    }
                }
                if (e == null) {
                    result.complete(v);
                } else {
                    result.completeExceptionally(e);
                }
                if (next != null) {
                    scheduler.execute(next);
                }
            });
        };
        synchronized (waitingToRead) {
            if (reading >= PARALLEL_MAILBOXES) {
                waitingToRead.add(run);
                return result;
            }
            reading++;
        }
        run.run();
        return result;
    }

    /** Reads every day of every mailbox: {@link #poll(Identity, boolean)} with {@code false}. */
    public CompletableFuture<List<ReceivedMessage>> poll(Identity id) {
        return poll(id, false);
    }

    /** A mailbox of one day. */
    private record Day(Box box, long epoch) {
    }

    /**
     * Reads every watched mailbox of {@code id} for new mail (spec 9.4),
     * several at a time, today's first. If one cannot be read, the others
     * still are, unless {@value #MAX_POLL_FAILURES} fail in a row; it is read
     * again by the next poll.
     *
     * @param quick whether to read the days before and after today only when
     *     that is an hour ago, or today has just begun or is about to end:
     *     new mail is nearly always in today's
     * @return the messages completed in this poll; if a mailbox could not be
     *     read, it fails with the first reason, and what was completed is in
     *     {@link #messages}
     */
    public CompletableFuture<List<ReceivedMessage>> poll(Identity id, boolean quick) {
        sendDueDeletions(); // those left waiting when the client stopped
        List<Box> boxes = new ArrayList<>();
        List<Day> days = new ArrayList<>();
        java.util.Set<Box> inFull = new java.util.HashSet<>();
        long now = scheduler.now();
        long current = Protocol.epoch(now);
        long oldest = current - config.retention().toDays();
        synchronized (this) {
            MailState.Account acc = account(id);
            readToEnd.values().removeIf(t -> now - t >= OTHER_DAYS_MILLIS);
            leftOver.values().removeIf(t -> now - t >= OTHER_DAYS_MILLIS);
            acc.handled.values().removeIf(t -> t + config.retention().toMillis() <= now);
            acc.contacts.values().removeIf(c -> c.outOfUse(config, now));
            dropStalePending(id, now);
            // never read before: mail can have come since the identity was made
            long made = id.keys().stream().mapToLong(k -> Protocol.epoch(k.from())).min().orElse(current);
            for (Contact c : acc.contacts.values()) {
                c.retired.removeIf(x -> x.until() <= now);
            }
            boxes.add(new Box(id.ah(), true, acc.lastEpoch.getOrDefault(id.ah(), made - 1)));
            for (Contact c : acc.contacts.values()) {
                if (c.watchesMyPair(config, now)) {
                    boxes.add(new Box(c.myPair, false, acc.lastEpoch.getOrDefault(c.myPair, c.myPairFrom - 1)));
                }
                for (Contact.Retired x : c.retired) {
                    boxes.add(new Box(x.pair(), false, acc.lastEpoch.getOrDefault(x.pair(), x.from() - 1)));
                }
            }
            acc.lastEpoch.keySet().retainAll(boxes.stream().map(Box::base).collect(Collectors.toList()));
            boolean nearMidnight = Protocol.epoch(now - OTHER_DAYS_MILLIS) != current
                    || Protocol.epoch(now + OTHER_DAYS_MILLIS) != current;
            for (Box b : boxes) {
                days.add(new Day(b, current));
                Long full = readInFull.get(b.base());
                if (!quick || nearMidnight || b.fromEpoch() < current || full == null
                        || now - full >= OTHER_DAYS_MILLIS) {
                    inFull.add(b);
                }
            }
            for (Box b : boxes) {
                if (inFull.contains(b)) {
                    for (long e = Math.max(oldest, Math.min(b.fromEpoch(), current - 1)); e <= current + 1; e++) {
                        if (e != current) {
                            days.add(new Day(b, e));
                        }
                    }
                }
            }
        }
        List<ReceivedMessage> got = java.util.Collections.synchronizedList(new ArrayList<>());
        java.util.Set<Box> unread = java.util.concurrent.ConcurrentHashMap.newKeySet();
        Throwable[] reason = new Throwable[1];
        int[] failures = new int[1]; // in a row
        List<CompletableFuture<Void>> all = new ArrayList<>();
        for (Day d : days) {
            Box b = d.box();
            all.add(inTurn(() -> {
                synchronized (failures) {
                    if (failures[0] >= MAX_POLL_FAILURES) {
                        unread.add(b);
                        return CompletableFuture.completedFuture(null);
                    }
                }
                Reading r = new Reading(id, b.at(d.epoch()), b.pub(), d.epoch(), quick, got);
                return readMailbox(r, IndexCursor.START).handle((ok, x) -> {
                    synchronized (failures) {
                        if (x == null) {
                            failures[0] = 0;
                            if (r.cutShort) {
                                unread.add(b); // the next poll goes on, also when the day is over
                            }
                        } else {
                            failures[0]++;
                            unread.add(b);
                            if (reason[0] == null) {
                                reason[0] = x instanceof CompletionException && x.getCause() != null ? x.getCause() : x;
                            }
                        }
                    }
                    return null;
                });
            }));
        }
        return CompletableFuture.allOf(all.toArray(new CompletableFuture<?>[0])).thenCompose(v -> {
            synchronized (this) {
                MailState.Account acc = state.account(id.address());
                if (acc != null) { // not deleted meanwhile
                    for (Box b : boxes) {
                        if (!unread.contains(b)) {
                            acc.lastEpoch.put(b.base(), current);
                            if (inFull.contains(b)) {
                                readInFull.put(b.base(), now);
                            }
                        }
                    }
                    if (unread.isEmpty()) {
                        lastPoll.put(id.ah(), scheduler.now());
                    }
                    save();
                }
            }
            return reason[0] == null ? CompletableFuture.completedFuture(List.copyOf(got))
                    : Futures.failed(reason[0]);
        });
    }

    /** When {@link #poll} last got through all mailboxes of {@code id}, or 0 if it has not since this was opened. */
    public synchronized long lastPoll(Identity id) {
        return lastPoll.getOrDefault(id.ah(), 0L);
    }

    /** The reading of one mailbox of one day. */
    private final class Reading {
        final long began = scheduler.now();
        final Identity id;
        final Bytes32 mbx;
        final boolean pub;
        final long epoch;
        /** Whether it may stop where the last reading began. */
        final boolean quick;
        final List<ReceivedMessage> got;
        int pages;
        /** Pages with new entries, none of them mail for this identity. */
        int useless;
        /** An entry's packet was not found, so that it is looked for again. */
        boolean incomplete;
        /** There were more pages than one reading takes. */
        boolean cutShort;

        Reading(Identity id, Bytes32 mbx, boolean pub, long epoch, boolean quick, List<ReceivedMessage> got) {
            this.id = id;
            this.mbx = mbx;
            this.pub = pub;
            this.epoch = epoch;
            this.quick = quick;
            this.got = got;
        }
    }

    /** The most pages of a mailbox read at once: storage nodes keep no more entries. */
    static final int MAX_PAGES = 100;

    /**
     * Reads a mailbox one page at a time, newest first (spec 9.4), asking the
     * storage nodes only for entries with enough work: entries with old
     * times or too little work then cannot hide new mail. It ends after
     * {@code maxIndexRounds} pages of new entries that were not mail for the
     * reader. Pages that brought mail do not count, nor do those that were
     * dealt with before: a long mail has thousands of entries, which stay for
     * some hours after they were read and would hide the rest of it. A quick
     * reading ends at the first page with nothing new, if all was read before.
     */
    private CompletableFuture<Void> readMailbox(Reading r, IndexCursor after) {
        Identity id = r.id;
        int minPow;
        synchronized (this) {
            minPow = r.pub ? id.powIn(r.epoch) : 0;
        }
        return dht.retrieveIndex(r.mbx, minPow, after).thenCompose(page -> {
            List<IndexPacket.Entry> todo = new ArrayList<>();
            boolean known;
            synchronized (this) {
                MailState.Account acc = account(id);
                for (IndexPacket.Entry e : page.entries()) {
                    if (acc.handled.containsKey(e.key())) {
                        continue;
                    }
                    if (r.pub && e.pow().difficulty() < minPow) {
                        continue; // spec 8.4: not enough work for the public mailbox
                    }
                    Missing m = missing.get(new Wanted(id.address(), e.key()));
                    if (m != null && scheduler.now() < m.next()) {
                        r.incomplete = true;
                        continue; // looked for not long ago
                    }
                    if (fetching.add(new Wanted(id.address(), e.key()))) {
                        todo.add(e);
                    } else {
                        r.incomplete = true; // another poll has it in hand
                    }
                }
                known = readToEnd.containsKey(r.mbx);
            }
            r.pages++;
            if (todo.isEmpty()) {
                if (r.incomplete) {
                    notToEnd(r);
                }
                return r.quick && known ? CompletableFuture.completedFuture(null) : nextPage(r, page);
            }
            Deletions del = new Deletions();
            CompletableFuture<Void> failure = new CompletableFuture<>();
            List<java.util.function.Supplier<CompletableFuture<Void>>> tasks = new ArrayList<>();
            for (IndexPacket.Entry e : todo) {
                tasks.add(() -> {
                    if (closed) { // there is no key to open the rest with; what was saved is still deleted below
                        failure.completeExceptionally(new IllegalStateException("the mail client is closed"));
                        return CompletableFuture.completedFuture(null);
                    }
                    return fetch(id, r.mbx, e, r.pub, r.got, del).handle((ok, x) -> {
                        if (x != null) {
                            failure.completeExceptionally(x); // the others are read all the same
                        }
                        if (x != null || !ok) {
                            r.incomplete = true;
                        }
                        if (x == null && ok) {
                            fetchLanes.succeeded();
                        } else if (x != null || !r.pub) { // in a public mailbox, anyone can name what is not there
                            fetchLanes.failed();
                        }
                        return null;
                    });
                });
            }
            return fetchLanes.run(r, tasks)
                    .whenComplete((v, x) -> {
                        synchronized (this) {
                            todo.forEach(e -> fetching.remove(new Wanted(id.address(), e.key())));
                            if (x != null || r.incomplete) {
                                notToEnd(r);
                            }
                        }
                    })
                    .thenCompose(v -> del.send(r.mbx))
                    .thenCompose(v -> failure.isDone() ? failure : CompletableFuture.completedFuture(null))
                    .thenCompose(v -> {
                        if (del.isEmpty()) {
                            r.useless++;
                        }
                        return nextPage(r, page);
                    });
        });
    }

    private synchronized void notToEnd(Reading r) {
        readToEnd.remove(r.mbx);
        leftOver.put(r.mbx, scheduler.now());
    }

    private CompletableFuture<Void> nextPage(Reading r, DhtNode.IndexPage page) {
        if (!page.next().isPresent()) {
            synchronized (this) {
                // another reading that began later, or ended meanwhile, may have left something
                if (!r.incomplete && leftOver.getOrDefault(r.mbx, Long.MIN_VALUE) < r.began) {
                    readToEnd.put(r.mbx, scheduler.now());
                }
            }
            return CompletableFuture.completedFuture(null);
        }
        if (r.useless >= config.maxIndexRounds() || r.pages >= MAX_PAGES) {
            r.cutShort = true;
            return CompletableFuture.completedFuture(null);
        }
        return readMailbox(r, page.next().get());
    }

    /**
     * The deletions of one round (spec 9.5): {@code D} for each Email packet
     * as it is saved, on the nodes its retrieval found, and the Index
     * entries in one {@code X} per {@link IndexDeleteRequest#MAX_ITEMS} at
     * the end. Sending one {@code X} per fragment cost a lookup and a request
     * each, and a peer allows only a few requests a second.
     */
    private final class Deletions {
        private final List<IndexDeleteRequest.Item> items = new ArrayList<>();
        private final List<CompletableFuture<?>> pending = new ArrayList<>();
        private final List<List<I2PDestination>> where = new ArrayList<>();

        synchronized boolean isEmpty() {
            return items.isEmpty();
        }

        synchronized void add(Bytes32 key, Bytes32 da, List<I2PDestination> nodes) {
            items.add(new IndexDeleteRequest.Item(key, da));
            where.add(nodes);
        }

        /**
         * Deletes what this round read: at once, or after a random delay of up
         * to {@code deletionDelay}, so that the time of the deletion does not
         * tell the sender when this reader was online (spec 9.8). Deletions
         * waiting are kept in the store and sent at a later check if the
         * client stops meanwhile.
         */
        CompletableFuture<Void> send(Bytes32 mbx) {
            List<IndexDeleteRequest.Item> its;
            List<List<I2PDestination>> at;
            synchronized (this) {
                its = new ArrayList<>(items);
                at = new ArrayList<>(where);
            }
            if (its.isEmpty()) {
                return CompletableFuture.completedFuture(null);
            }
            if (deletionDelayMillis > 0) {
                long due = scheduler.now() + (long) (random.nextDouble() * deletionDelayMillis);
                deferDeletions(mbx, its, due);
                return CompletableFuture.completedFuture(null);
            }
            return deleteNow(mbx, its, at).thenApply(done -> null);
        }
    }

    /**
     * Sends {@code D} and {@code X} for {@code items}.
     *
     * @return the keys for which at least one node each confirmed both
     */
    private CompletableFuture<java.util.Set<Bytes32>> deleteNow(Bytes32 mbx, List<IndexDeleteRequest.Item> items,
            List<List<I2PDestination>> nodes) {
        java.util.Set<Bytes32> done = java.util.concurrent.ConcurrentHashMap.newKeySet();
        List<CompletableFuture<?>> all = new ArrayList<>();
        for (int i = 0; i < items.size(); i += IndexDeleteRequest.MAX_ITEMS) {
            int end = Math.min(items.size(), i + IndexDeleteRequest.MAX_ITEMS);
            List<IndexDeleteRequest.Item> part = List.copyOf(items.subList(i, end));
            CompletableFuture<Boolean> index = confirmed(dht.deleteIndexEntries(mbx, part));
            for (int j = i; j < end; j++) {
                Bytes32 key = items.get(j).key();
                all.add(confirmed(dht.deleteEmail(key, items.get(j).da(), nodes == null ? List.of() : nodes.get(j)))
                        .thenCombine(index, (d, x) -> d && x && done.add(key)));
            }
        }
        return CompletableFuture.allOf(all.toArray(new CompletableFuture<?>[0])).thenApply(v -> done);
    }

    private static CompletableFuture<Boolean> confirmed(CompletableFuture<Integer> nodes) {
        return nodes.handle((n, e) -> e == null && n > 0);
    }

    // ---- deletions that wait

    static final String DEFERRED = "deferred";
    private long deletionDelayMillis;
    /** The round of deletions under way; several polls start at once and must not each send them. */
    private CompletableFuture<Void> deleting = CompletableFuture.completedFuture(null);

    /** The longest random wait before deleting what was read; 0 deletes at once (default). */
    public synchronized void setDeletionDelay(java.time.Duration max) {
        deletionDelayMillis = max.toMillis();
    }

    private record Deferred(Bytes32 mbx, Bytes32 key, Bytes32 da, long due) {
    }

    private synchronized List<Deferred> readDeferred() {
        List<Deferred> out = new ArrayList<>();
        try {
            if (!store.exists(DEFERRED)) {
                return out;
            }
            java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(store.read(DEFERRED));
            int n = b.getInt();
            for (int i = 0; i < n; i++) {
                byte[] m = new byte[32];
                byte[] k = new byte[32];
                byte[] d = new byte[32];
                b.get(m).get(k).get(d);
                out.add(new Deferred(Bytes32.of(m), Bytes32.of(k), Bytes32.of(d), b.getLong()));
            }
        } catch (IOException | DecryptionException | RuntimeException e) {
            LOG.log(Level.WARNING, "cannot read the deletions that wait; they are dropped", e);
        }
        return out;
    }

    private synchronized void writeDeferred(List<Deferred> all) {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(4 + all.size() * 104);
        b.putInt(all.size());
        for (Deferred d : all) {
            b.put(d.mbx().bytes()).put(d.key().bytes()).put(d.da().bytes()).putLong(d.due());
        }
        try {
            store.write(DEFERRED, b.array());
        } catch (IOException e) {
            LOG.log(Level.WARNING, "cannot save the deletions that wait", e);
        }
    }

    private void deferDeletions(Bytes32 mbx, List<IndexDeleteRequest.Item> items, long due) {
        synchronized (this) {
            List<Deferred> all = readDeferred();
            for (IndexDeleteRequest.Item i : items) {
                all.add(new Deferred(mbx, i.key(), i.da(), due));
            }
            writeDeferred(all);
        }
        scheduler.schedule(Math.max(0, due - scheduler.now()), this::sendDueDeletions);
    }

    /**
     * Sends the deletions whose time has come. Those nobody confirmed wait for
     * the next check, until the DHT has dropped the packets by itself.
     */
    synchronized CompletableFuture<Void> sendDueDeletions() {
        if (closed || !deleting.isDone()) {
            return deleting;
        }
        long now = scheduler.now();
        Map<Bytes32, List<IndexDeleteRequest.Item>> due = new java.util.LinkedHashMap<>();
        for (Deferred d : readDeferred()) {
            if (d.due() <= now) {
                due.computeIfAbsent(d.mbx(), k -> new ArrayList<>()).add(new IndexDeleteRequest.Item(d.key(), d.da()));
            }
        }
        List<CompletableFuture<?>> all = new ArrayList<>();
        for (Map.Entry<Bytes32, List<IndexDeleteRequest.Item>> e : due.entrySet()) {
            all.add(deleteNow(e.getKey(), e.getValue(), null).thenAccept(done -> {
                synchronized (this) {
                    if (closed) {
                        return;
                    }
                    List<Deferred> rest = readDeferred();
                    rest.removeIf(d -> d.mbx().equals(e.getKey()) && done.contains(d.key())
                            || d.due() + config.retention().toMillis() <= now);
                    writeDeferred(rest);
                }
            }));
        }
        deleting = CompletableFuture.allOf(all.toArray(new CompletableFuture<?>[0])).exceptionally(t -> null);
        return deleting;
    }

    /**
     * Whether every fragment of a sent mail has been deleted by its
     * recipient, that is, received (spec 9.8). Through relays when the
     * network sends through them.
     */
    public CompletableFuture<Boolean> delivered(List<Bytes32> keys, List<Bytes32> dvs) {
        List<CompletableFuture<Boolean>> fs = new ArrayList<>();
        for (int i = 0; i < keys.size(); i++) {
            fs.add(dht.queryDeletion(keys.get(i), dvs.get(i)).thenApply(java.util.Optional::isPresent)
                    .exceptionally(t -> false));
        }
        return CompletableFuture.allOf(fs.toArray(new CompletableFuture<?>[0]))
                .thenApply(v -> !fs.isEmpty() && fs.stream().allMatch(CompletableFuture::join));
    }

    /**
     * Fetches, opens and saves one fragment, then deletes it from the DHT.
     *
     * @return whether the entry was dealt with (opened or found not to be ours)
     */
    private CompletableFuture<Boolean> fetch(Identity id, Bytes32 mbx, IndexPacket.Entry entry, boolean pub,
            List<ReceivedMessage> got, Deletions del) {
        return dht.retrieveEmailAt(entry.key()).thenCompose(located -> {
            if (!located.value().isPresent()) {
                if (perhapsLater(new Wanted(id.address(), entry.key()), pub)) {
                    return CompletableFuture.completedFuture(false);
                }
                // its packet never came: not ours to wait for, and an entry
                // cannot be deleted without its DA, so remember it as handled
                synchronized (this) {
                    account(id).handled.put(entry.key(), scheduler.now());
                    save();
                }
                return CompletableFuture.completedFuture(true);
            }
            EmailPacket e = located.value().get();
            Fragment f;
            synchronized (this) {
                MailState.Account acc = account(id);
                try {
                    Identity.Opened o = id.open(e, params);
                    f = o.fragment();
                    if (f.header() != null && id.isSinceReplaced(o.key())) {
                        knowing.add(f.msid());
                    }
                } catch (DecryptionException | MalformedPacketException | InvalidPacketException ex) {
                    // spec 9.4: not openable, perhaps not ours: leave it in the DHT
                    acc.handled.put(entry.key(), scheduler.now());
                    save();
                    return CompletableFuture.completedFuture(true);
                }
                missing.remove(new Wanted(id.address(), entry.key()));
                if (pub && f.nfr() > params.pubMaxFragments()) {
                    // spec 7.2: more than a public mailbox takes; anyone can write there, so nothing is kept
                    acc.handled.put(entry.key(), scheduler.now());
                    save();
                    return CompletableFuture.completedFuture(true);
                }
                if (store.exists(droppedName(id, f.msid()))) {
                    // the user has given this mail up: off the network with the rest of it, but not kept
                    acc.handled.put(entry.key(), scheduler.now());
                    save();
                    del.add(entry.key(), f.da(), located.nodes());
                    return CompletableFuture.completedFuture(true);
                }
                try {
                    store.write(pendingName(id, f.msid(), f.frid()), f.encode(params.fragmentSize()));
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
                acc.handled.put(entry.key(), scheduler.now());
                if (!pub) {
                    movedTo(acc, mbx);
                }
                save();
            }
            // spec 9.5: saved on the device, so delete from the DHT
            del.add(entry.key(), f.da(), located.nodes());
            if (!pub && f.nfr() > 1) {
                arrives(id, mbx, f.msid());
            }
            assemble(id, f.msid(), f.nfr(), got);
            return CompletableFuture.completedFuture(true);
        });
    }

    /**
     * The mails, by MSID, whose sender information was sealed to a key made
     * with or after the signing key of now: if one is signed, its signer has
     * seen the certificate. Forgotten when the program ends; then the next one tells.
     */
    private final java.util.Set<Bytes32> knowing = java.util.Collections.newSetFromMap(
            new java.util.LinkedHashMap<>() {
                private static final long serialVersionUID = 1L;

                @Override
                protected boolean removeEldestEntry(Map.Entry<Bytes32, Boolean> eldest) {
                    return size() > 1000;
                }
            });

    /** Mail came into the private mailbox {@code mbx}; the ones offered to that correspondent before are given up soon. */
    private void movedTo(MailState.Account acc, Bytes32 mbx) {
        long now = scheduler.now();
        for (Contact c : acc.contacts.values()) {
            if (!c.retired.isEmpty() && c.myPair != null) {
                for (long d = Protocol.epoch(now) - 1; d <= Protocol.epoch(now) + 1; d++) {
                    if (Mailboxes.pair(c.myPair, d).equals(mbx)) {
                        c.usesMyPair(now);
                        return;
                    }
                }
            }
        }
    }

    // ---- mail that is arriving

    /** A mail of which some fragments came from a private mailbox, and others did not yet. */
    private static final class Arriving {
        final Identity id;
        final Bytes32 mbx;
        long last;

        Arriving(Identity id, Bytes32 mbx) {
            this.id = id;
            this.mbx = mbx;
        }
    }

    /** By MSID, the oldest first. */
    private final Map<Bytes32, Arriving> arriving = new java.util.LinkedHashMap<>();
    private static final int MAX_ARRIVING = 100;
    /**
     * How often a mailbox is read in which mail is arriving, on average. The
     * time is random, and each mailbox has its own: in step, the mailboxes of
     * two identities would show that they belong together.
     */
    static final long ARRIVING_POLL_MILLIS = 20_000L;
    /** For how long after the last fragment. A correspondent can begin mail that never becomes whole. */
    static final long ARRIVING_MILLIS = 900_000L;
    /**
     * How often at the most, for one mailbox of one day: some three hours. A
     * correspondent could otherwise begin one mail after the other, and see
     * to 20 seconds when this program is running.
     */
    static final int ARRIVING_MOST = 540;
    /** How many readings of one mailbox may be under way: one waits for its slowest fragment, which can take minutes. */
    static final int ARRIVING_READINGS = 3;

    /** The extra readings of one mailbox. */
    private static final class Extra {
        int underWay;
        int done;
        boolean scheduled;
    }

    /** By mailbox; as each is of one day, old ones are of no use. */
    private final Map<Bytes32, Extra> extras = new java.util.LinkedHashMap<>() {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<Bytes32, Extra> eldest) {
            return size() > 1000 && !eldest.getValue().scheduled && eldest.getValue().underWay == 0;
        }
    };
    private boolean started;

    private synchronized void arrives(Identity id, Bytes32 mbx, Bytes32 msid) {
        Arriving a = arriving.get(msid);
        if (a == null) {
            if (arriving.size() >= MAX_ARRIVING) {
                arriving.remove(arriving.keySet().iterator().next());
            }
            a = new Arriving(id, mbx);
            arriving.put(msid, a);
        }
        a.last = scheduler.now();
        if (started) {
            readAgain(mbx);
        }
    }

    /** Lets {@link #readArriving} run for {@code mbx} after a while, unless it is going to, or has done so too often. */
    private synchronized void readAgain(Bytes32 mbx) {
        Extra x = extras.computeIfAbsent(mbx, k -> new Extra());
        if (!closed && !x.scheduled && x.done < ARRIVING_MOST) {
            x.scheduled = true;
            schedule("arriving " + mbx.toHex(), ARRIVING_POLL_MILLIS / 2 + (long) (random.nextDouble() * ARRIVING_POLL_MILLIS),
                    () -> readArriving(mbx));
        }
    }

    /**
     * Reads a mailbox in which mail is arriving again and again until it
     * is there, without waiting for the next poll, or for the slowest fragment
     * of the last one: the last few of a long mail took a round of some
     * minutes each otherwise.
     */
    private void readArriving(Bytes32 mbx) {
        Identity id = null;
        Extra x;
        synchronized (this) {
            long now = scheduler.now();
            timers.remove("arriving " + mbx.toHex());
            x = extras.get(mbx);
            x.scheduled = false;
            arriving.values().removeIf(a -> now - a.last >= ARRIVING_MILLIS || state.account(a.id.address()) == null);
            for (Arriving a : arriving.values()) {
                if (a.mbx.equals(mbx)) {
                    id = a.id;
                }
            }
            if (closed || id == null) {
                return;
            }
            readAgain(mbx);
            if (x.underWay >= ARRIVING_READINGS) {
                return;
            }
            x.underWay++;
            x.done++;
        }
        CompletableFuture<Void> f;
        try {
            f = readMailbox(new Reading(id, mbx, false, Protocol.epoch(scheduler.now()), true,
                    java.util.Collections.synchronizedList(new ArrayList<>())), IndexCursor.START);
        } catch (RuntimeException e) { // locked, or the identity deleted, just now
            f = Futures.failed(e);
        }
        f.whenComplete((v, e) -> {
            synchronized (this) {
                x.underWay--;
            }
        });
    }

    /**
     * Notes that an Email packet was not found, and tells whether to look
     * again: at the next poll, then at growing intervals for
     * {@link #MISSING_GRACE_MILLIS}, so that entries without a packet, which
     * anyone can make, do not cost a lookup each at every poll. In a private
     * mailbox, which only the correspondent and the nodes around it know, it is
     * looked for at every poll for {@link #SOON_MILLIS} first: most likely it is
     * the last part of a long mail, which waits for it.
     */
    private synchronized boolean perhapsLater(Wanted key, boolean pub) {
        long now = scheduler.now();
        Missing m = missing.remove(key);
        long since = m == null ? now : m.since();
        boolean soon = !pub && now - since < SOON_MILLIS;
        int tries = m == null ? 1 : soon ? Math.min(m.tries() + 1, QUICK_TRIES) : m.tries() + 1;
        if (now - since >= MISSING_GRACE_MILLIS) {
            return false;
        }
        if (missing.size() >= MAX_MISSING) {
            missing.remove(missing.keySet().iterator().next());
        }
        // a correspondent can name any number of packets that do not exist
        long wait = soon ? tries < QUICK_TRIES ? 0 : SOON_AGAIN_MILLIS : tries < 2 ? 0 : Math.min(6 * 3_600_000L, 600_000L << Math.min(tries - 2, 10));
        missing.put(key, new Missing(since, tries, now + wait));
        return true;
    }

    /** What the files of an identity are named after: the address hash it had first. */
    private static String owner(Identity id) {
        return Bytes32.of((id.oldAddress() != null ? id.oldAddress() : id.address()).hash()).toHex().substring(0, 16);
    }

    /**
     * Drops the fragments of mail that stayed incomplete for longer than the
     * retention: the rest can no longer come, and anyone may send fragments
     * that never make a whole mail.
     */
    private synchronized void dropStalePending(Identity id, long now) {
        String prefix = "pending/" + owner(id) + "_";
        try {
            for (String n : store.list("pending")) {
                if (n.startsWith(prefix) && store.modified(n) + config.retention().toMillis() <= now) {
                    store.delete(n);
                }
            }
        } catch (IOException e) {
            LOG.log(Level.FINE, "could not clean up incomplete mail", e);
        }
    }

    private static String pendingName(Identity id, Bytes32 msid, int frid) {
        return "pending/" + owner(id) + "_" + msid.toHex() + "_" + frid;
    }

    /** Marks a mail that was given up; it goes when fragments of the same age would. */
    private static String droppedName(Identity id, Bytes32 msid) {
        return "pending/" + owner(id) + "_" + msid.toHex() + DROPPED;
    }

    /**
     * Puts a message together if all its {@code nfr} fragments are saved
     * (spec 7.2, 9.4). The fragments are read only then: reading them all
     * after each one made a long mail quadratic.
     */
    private synchronized void assemble(Identity id, Bytes32 msid, int nfr, List<ReceivedMessage> got) {
        String prefix = "pending/" + owner(id) + "_" + msid.toHex() + "_";
        List<Fragment> fs = new ArrayList<>();
        List<String> names = new ArrayList<>();
        try {
            for (String n : store.list("pending")) {
                if (n.startsWith(prefix)) {
                    names.add(n);
                }
            }
            if (names.size() < nfr) {
                return;
            }
            arriving.remove(msid);
            for (String n : names) {
                fs.add(Fragment.decode(store.read(n), params));
            }
            MessageCodec.Assembled a;
            try {
                a = MessageCodec.assemble(fs, id.ah());
            } catch (MailException ex) {
                LOG.log(Level.WARNING, "discarding message " + msid + ": " + ex.getMessage());
                for (String n : names) {
                    store.delete(n);
                }
                return;
            }
            MailHeader h = a.header();
            Address signer = h.isSigned() ? h.senderAddress() : null;
            HeaderFilter.Unproven unproven = null;
            boolean drop = unwanted.test(id, signer); // before anything is noted of the signer
            try {
                HeaderFilter.Why why = drop || signer == null ? null : whyNot(account(id), signer, h, a.certificate());
                if (why != null) {
                    unproven = new HeaderFilter.Unproven(why, signer);
                    signer = null;
                }
            } catch (InvalidPacketException ex) {
                LOG.log(Level.WARNING, "discarding message " + msid + ": " + ex.getMessage());
                for (String n : names) {
                    store.delete(n);
                }
                return;
            }
            if (drop || unproven != null && unwanted.test(id, null)) {
                LOG.log(Level.INFO, "dropping a mail that the user does not take");
                for (String n : names) {
                    store.delete(n);
                }
                return;
            }
            ReceivedMessage m = new ReceivedMessage(msid, scheduler.now(), signer,
                    HeaderFilter.incoming(a.message(), signer, unproven));
            String name = "mail/" + owner(id) + "_" + msid.toHex();
            if (store.exists(name)) {
                // An MSID is no secret: replies carry it in References. Mail that came once is not replaced.
                LOG.log(Level.WARNING, "discarding a second message " + msid);
                for (String n : names) {
                    store.delete(n);
                }
                return;
            }
            store.write(name, m.encode());
            for (String n : names) {
                store.delete(n);
            }
            boolean knows = knowing.remove(msid);
            if (knows && signer != null && account(id).contacts.get(signer) != null
                    && account(id).contact(signer).knowsOurs(id.succession().hash())) {
                save();
            }
            Bytes32 pair = unproven != null ? null : h.trustedPairSecret();
            if (pair != null) {
                Contact c = account(id).contact(signer);
                c.theirPair = pair;
                c.theirPairFrom = h.pairFrom();
                c.theirPairReceived = scheduler.now();
                save();
            }
            got.add(m);
        } catch (IOException | DecryptionException | MalformedPacketException ex) {
            throw new UncheckedIOException(new IOException("cannot read saved fragments", ex));
        }
    }

    /**
     * Why a mail with a valid signature is still not shown to be of
     * {@code signer}, or {@code null} if it is: the signer may have replaced
     * their key (spec 8.3). Notes a certificate that came along. One that did
     * not come along is not fetched: whoever sent the mail could then see
     * at the storage nodes when it was read.
     */
    private HeaderFilter.Why whyNot(MailState.Account acc, Address signer, MailHeader h, Succession certificate)
            throws InvalidPacketException {
        Contact c = acc.contacts.get(signer);
        if (!h.isReplaced()) {
            return c != null && c.replacedKey() ? HeaderFilter.Why.OLD_KEY : null;
        }
        if (certificate != null) {
            check(certificate, signer);
            h.verifyWith(certificate);
            return acc.contact(signer).learn(certificate, config, scheduler.now()) ? null : HeaderFilter.Why.OLD_KEY;
        }
        return c != null && c.knows(h.succession(), h.senderKey()) ? null : HeaderFilter.Why.NO_CERTIFICATE;
    }

    /** Checks that {@code s} is a certificate of {@code of}, and not from the future. */
    private void check(Succession s, Address of) throws InvalidPacketException {
        s.verifyFor(Bytes32.of(of.hash()));
        if (s.since() > scheduler.now() + Protocol.BUNDLE_MAX_FUTURE.toMillis()) {
            throw new InvalidPacketException("the certificate is from the future");
        }
    }

    /**
     * A long mail of which some fragments are here.
     *
     * @param have how many
     * @param of how many there are
     * @param last when the last one came, in milliseconds
     * @param stalled whether that is so long ago that the sender has probably stopped
     */
    public record Incoming(Bytes32 msid, int have, int of, long last, boolean stalled) {
    }

    /** A sender tries each fragment for about half an hour; a phone that sends may sleep in between. */
    static final long STALLED_MILLIS = 3 * 3_600_000L;
    private static final String DROPPED = "_dropped";

    static final int MOST_INCOMING = 5;

    /** What {@link #incoming} found before, by the names of the fragments without their number. */
    private final Map<String, Incoming> counted = new HashMap<>();

    /**
     * The long mails that are arriving for {@code id}, as far as the fragments
     * on this device tell; nobody is asked. Only those with more fragments than
     * a public mailbox takes: anyone can send there parts of a mail that never
     * becomes whole. One of which nothing came for a day is left out, and of
     * many only the last {@link #MOST_INCOMING} are told: a correspondent can
     * begin as many as they like.
     */
    public synchronized List<Incoming> incoming(Identity id) throws IOException {
        String mine = "pending/" + owner(id) + "_";
        Map<String, List<String>> mails = new java.util.TreeMap<>();
        for (String n : store.list("pending")) {
            if (n.startsWith(mine)) {
                mails.computeIfAbsent(n.substring(0, n.lastIndexOf('_')), k -> new ArrayList<>()).add(n);
            }
        }
        mails.values().removeIf(names -> names.stream().anyMatch(n -> n.endsWith(DROPPED)));
        counted.keySet().removeIf(k -> k.startsWith(mine) && !mails.containsKey(k));
        long now = scheduler.now();
        List<Incoming> out = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : mails.entrySet()) {
            Incoming before = counted.get(e.getKey());
            int have = e.getValue().size();
            Incoming i = before;
            if (before == null) {
                try {
                    Fragment f = Fragment.decode(store.read(e.getValue().get(0)), params);
                    long last = 0;
                    for (String n : e.getValue()) {
                        last = Math.max(last, store.modified(n));
                    }
                    i = new Incoming(f.msid(), have, f.nfr(), last, false);
                } catch (DecryptionException | MalformedPacketException x) {
                    LOG.log(Level.FINE, "cannot read a fragment", x);
                    continue;
                }
            } else if (before.have() != have) {
                i = new Incoming(before.msid(), have, before.of(), now, false);
            }
            counted.put(e.getKey(), i);
            if (i.of() > params.pubMaxFragments() && now - i.last() < MISSING_GRACE_MILLIS) {
                out.add(new Incoming(i.msid(), i.have(), i.of(), i.last(), now - i.last() >= STALLED_MILLIS));
            }
        }
        out.sort(java.util.Comparator.comparingLong(Incoming::last).reversed());
        return List.copyOf(out.subList(0, Math.min(MOST_INCOMING, out.size())));
    }

    /**
     * Gives up a mail of which only some fragments are here: deletes them, and
     * keeps none that still come. Does nothing if there are none.
     */
    public synchronized void dropIncoming(Identity id, Bytes32 msid) throws IOException {
        arriving.remove(msid);
        String prefix = "pending/" + owner(id) + "_" + msid.toHex() + "_";
        List<String> names = store.list("pending").stream().filter(n -> n.startsWith(prefix)).collect(Collectors.toList());
        if (names.isEmpty()) {
            return;
        }
        store.write(droppedName(id, msid), new byte[0]); // first, or one that comes meanwhile would stay
        for (String n : names) {
            if (!n.endsWith(DROPPED)) {
                store.delete(n);
            }
        }
    }

    /** The messages saved for {@code id}, oldest first. */
    public synchronized List<ReceivedMessage> messages(Identity id) throws IOException {
        List<ReceivedMessage> out = new ArrayList<>();
        String prefix = "mail/" + owner(id) + "_";
        for (String n : store.list("mail")) {
            if (n.startsWith(prefix)) {
                try {
                    out.add(ReceivedMessage.decode(store.read(n)));
                } catch (DecryptionException | MalformedPacketException e) {
                    throw new IOException("cannot read " + n, e);
                }
            }
        }
        out.sort(java.util.Comparator.comparingLong(ReceivedMessage::received));
        return out;
    }

    /** Whether a message is there, without reading it. */
    public synchronized boolean hasMessage(Identity id, Bytes32 msid) {
        return store.exists("mail/" + owner(id) + "_" + msid.toHex());
    }

    /**
     * The IDs of the messages saved for {@code id}, without reading them; in
     * no particular order.
     */
    public synchronized List<Bytes32> messageIds(Identity id) throws IOException {
        List<Bytes32> out = new ArrayList<>();
        String prefix = "mail/" + owner(id) + "_";
        for (String n : store.list("mail")) {
            if (n.startsWith(prefix)) {
                try {
                    out.add(Bytes32.fromHex(n.substring(prefix.length())));
                } catch (IllegalArgumentException e) {
                    LOG.log(Level.WARNING, "ignoring " + n);
                }
            }
        }
        return out;
    }

    /** One saved message, or {@code null} if there is none with that ID. */
    public synchronized ReceivedMessage message(Identity id, Bytes32 msid) throws IOException {
        String name = "mail/" + owner(id) + "_" + msid.toHex();
        if (!store.exists(name)) {
            return null;
        }
        try {
            return ReceivedMessage.decode(store.read(name));
        } catch (DecryptionException | MalformedPacketException e) {
            throw new IOException("cannot read " + name, e);
        }
    }

    /** Removes a message from the device. */
    public synchronized void deleteMessage(Identity id, Bytes32 msid) throws IOException {
        store.delete("mail/" + owner(id) + "_" + msid.toHex());
    }

    // ---- maintenance

    /**
     * Rotates and erases encryption keys of every identity, and publishes a
     * bundle where a key was made or the last publication is 24 hours old.
     */
    public CompletableFuture<Void> maintain() {
        List<Identity> publish = new ArrayList<>();
        synchronized (this) {
            long now = scheduler.now();
            for (MailState.Account a : state.accounts) {
                Identity id = a.identity;
                boolean rotated = id.rotate(config, now, random);
                if (rotated || id.powUnpublished() || now - id.published() >= config.bundleRepublish().toMillis()) {
                    publish.add(id);
                }
            }
            save();
        }
        List<CompletableFuture<Void>> fs = new ArrayList<>();
        for (Identity id : publish) {
            fs.add(publishBundle(id).exceptionally(e -> {
                LOG.log(Level.WARNING, "could not publish a key bundle", e);
                return null;
            }));
        }
        return CompletableFuture.allOf(fs.toArray(new CompletableFuture<?>[0]));
    }

    /**
     * Starts maintenance every hour (the first one now) and, if
     * {@code pollInterval} is not {@code null}, polls every identity at that
     * interval ({@code POLL_INTERVAL}, pending), {@link #poll(Identity, boolean) quickly}.
     * From then on the rest of a mail of which a part has come is fetched
     * sooner, whoever polls.
     */
    public synchronized void start(Duration pollInterval) {
        started = true;
        every("maintain", 0, 3_600_000L, this::maintain);
        if (pollInterval != null) {
            every("poll", pollInterval.toMillis(), pollInterval.toMillis(), this::pollAll);
        }
    }

    private CompletableFuture<Void> pollAll() {
        List<CompletableFuture<?>> all = new ArrayList<>();
        for (Identity id : identities()) {
            all.add(poll(id, true).handle((r, e) -> null));
        }
        return CompletableFuture.allOf(all.toArray(new CompletableFuture<?>[0]));
    }

    private void every(String kind, long first, long period,
            java.util.function.Supplier<CompletableFuture<Void>> task) {
        Runnable[] run = new Runnable[1];
        run[0] = () -> task.get().whenComplete((v, e) -> schedule(kind, period, run[0]));
        schedule(kind, first, run[0]);
    }

    private synchronized void schedule(String kind, long delay, Runnable r) {
        if (!closed) {
            timers.put(kind, scheduler.schedule(delay, r));
        }
    }

    /**
     * Stops polling and upkeep, and erases the secret keys. Mail that is being
     * sent goes on: all that is needed for it was made at the start of
     * {@link #send}.
     */
    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        List<MailState.Account> all = List.copyOf(state.accounts);
        state.accounts.clear();
        all.forEach(a -> a.identity.destroy());
        for (Scheduler.Cancellable t : timers.values()) {
            t.cancel();
        }
        timers.clear();
    }
}
