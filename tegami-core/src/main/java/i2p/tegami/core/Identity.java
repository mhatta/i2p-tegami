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

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.crypto.DecryptionException;
import i2p.tegami.crypto.Hashes;
import i2p.tegami.crypto.Labels;
import i2p.tegami.crypto.ReserveCopy;
import i2p.tegami.crypto.ReserveKey;
import i2p.tegami.crypto.XWing;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.InvalidPacketException;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.Fragment;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.Succession;

/**
 * A mail identity (spec 4.1): the long-term signing key and the reserve key,
 * which give the address, and the encryption keys, which are rotated.
 *
 * <p>Rotation (spec 3.3): a new X-Wing key is made some time before the newest one
 * expires, at least {@code rotateBefore}; it is valid for {@code kemLifetime}.
 * The time is another for each key, and stands in the bundle as {@code FROM}
 * whenever the program gets to it: everybody can read the bundles, and two
 * addresses whose keys were made at the same moment belong to the same person.
 * Old secret keys are kept until {@code UNTIL + RETENTION}, so mail sealed
 * with them can still be opened, and then erased. The bundle published is
 * always the one for the newest key; the DHT keeps only the bundle with the
 * latest {@code FROM} (spec 4.3).
 *
 * <p>Not thread safe; {@link MailClient} guards it.
 */
public final class Identity {
    /** One encryption key: the X-Wing seed and its validity. */
    public record KemKey(byte[] seed, long from, long until) {
        public KemKey {
            seed = seed.clone();
        }

        @Override
        public byte[] seed() {
            return seed.clone();
        }

        public byte[] publicKey() {
            return XWing.publicKey(seed);
        }

        public byte[] kemId() {
            return KeyBundle.kemIdOf(publicKey());
        }

        void erase() {
            Arrays.fill(seed, (byte) 0);
        }
    }

    private String name;
    private CompositeSignature.PrivateKey signingKey;
    private ReserveKey reserveKey;
    /** {@code KH}: the hash of the signing key that the address was made with. */
    private final byte[] keyHash;
    /** For {@link #signingKey}, or {@code null} if it is the first one. */
    private Succession succession;
    /** When the user last showed that they have a copy of the reserve key, or 0. */
    private long copied;
    private final Address address;
    private final Address oldAddress;
    private final List<KemKey> keys = new ArrayList<>();
    private int pow;
    /** The least that senders may still know of as asked for, from before {@link #pow} was changed. */
    private int powBefore;
    /** The day a bundle that asks for {@link #pow} was published, or 0 if none was since it was changed. */
    private long powEpoch;
    private long published;

    /** @param oldAddress the version 1 address it had until 0.3.0, or {@code null} */
    Identity(String name, CompositeSignature.PrivateKey signingKey, ReserveKey reserveKey, Address oldAddress, int pow,
            List<KemKey> keys, long published) {
        this(name, signingKey, null, reserveKey, 0, oldAddress, pow, keys, published);
    }

    /**
     * @param succession the certificate for {@code signingKey}, or {@code null} if the address was made with it
     * @param reserveKey perhaps only its public half
     * @param copied     see {@link #copied}
     */
    Identity(String name, CompositeSignature.PrivateKey signingKey, Succession succession, ReserveKey reserveKey,
            long copied, Address oldAddress, int pow, List<KemKey> keys, long published) {
        this.name = name;
        this.signingKey = signingKey;
        this.succession = succession;
        this.reserveKey = reserveKey;
        this.copied = copied;
        this.keyHash = succession == null ? Address.keyHash(signingKey.publicKey()) : succession.keyHash();
        this.address = Address.of(keyHash, reserveKey.hash());
        this.oldAddress = oldAddress;
        this.pow = pow;
        this.powBefore = pow;
        this.keys.addAll(keys);
        this.published = published;
    }

    /** A new identity with one encryption key valid from {@code now}. */
    public static Identity create(String name, int pow, MailConfig config, long now, SecureRandom random) {
        Identity id = new Identity(name, CompositeSignature.generate(random), ReserveKey.generate(random), null,
                pow, List.of(), 0);
        // not when it was made: two made one after the other would show that they belong together
        id.keys.add(newKey(config, now - random.nextLong(MADE_SPREAD_MILLIS), random));
        return id;
    }

    /** The first key of an address says that it is valid since some time within this before it was made. */
    static final long MADE_SPREAD_MILLIS = 86_400_000L;
    /** The same for a key that is made for all addresses at once ({@link #renew(MailConfig, long, SecureRandom)}). */
    static final long RENEW_SPREAD_MILLIS = 3_600_000L;

    /**
     * When the key after {@code k} is due: {@code rotateBefore} before the end
     * of {@code k} and up to half as long again, by chance. The chance comes
     * from the key itself, so that nothing has to be kept.
     */
    static long nextDue(KemKey k, MailConfig config) {
        long most = config.rotateBefore().toMillis() / 2;
        byte[] seed = k.seed();
        try {
            long chance = java.nio.ByteBuffer.wrap(Hashes.h(Labels.ROTATE, seed)).getLong();
            return k.until() - config.rotateBefore().toMillis() - Long.remainderUnsigned(chance, most + 1);
        } finally {
            Arrays.fill(seed, (byte) 0);
        }
    }

    private static KemKey newKey(MailConfig config, long now, SecureRandom random) {
        byte[] seed = new byte[XWing.SEED_SIZE];
        random.nextBytes(seed);
        return new KemKey(seed, now, now + config.kemLifetime().toMillis());
    }

    public String name() {
        return name;
    }

    void setName(String name) {
        this.name = name;
    }

    /** Overwrites the secret keys in memory, once the identity is deleted. */
    void destroy() {
        for (KemKey k : keys) {
            k.erase();
        }
        signingKey.destroy();
        reserveKey.destroy();
    }

    public Address address() {
        return address;
    }

    /** The version 1 address it had until 0.3.0, or {@code null} if it is newer. */
    public Address oldAddress() {
        return oldAddress;
    }

    /** The address hash {@code AH}. */
    public Bytes32 ah() {
        return Bytes32.of(address.hash());
    }

    CompositeSignature.PrivateKey signingKey() {
        return signingKey;
    }

    ReserveKey reserveKey() {
        return reserveKey;
    }

    /** The certificate for the signing key, or {@code null} if it is the first one. */
    Succession succession() {
        return succession;
    }

    /** When the signing key was replaced last (Unix ms), 0 if never. */
    public long replaced() {
        return succession == null ? 0 : succession.since();
    }

    /** Whether the secret half of the reserve key is in this store. */
    public boolean hasReserveKey() {
        return reserveKey.hasSeed();
    }

    /** When the user last showed that they have a copy of the reserve key (Unix ms), 0 if never. */
    public long copied() {
        return copied;
    }

    void setCopied(long when) {
        copied = when;
    }

    /** What to write down; fails if the reserve key is not here any more. */
    ReserveCopy reserveCopy() {
        byte[] seed = reserveKey.seed();
        try {
            return new ReserveCopy(seed, keyHash);
        } finally {
            Arrays.fill(seed, (byte) 0);
        }
    }

    /** Whether {@code c} is a copy of this identity's reserve key; slow if that is not here. */
    boolean isCopy(ReserveCopy c) {
        return hasReserveKey() ? reserveCopy().toString().equals(c.toString()) : c.address().equals(address);
    }

    /** Leaves only the public half of the reserve key here. */
    void forgetReserveKey() {
        ReserveKey whole = reserveKey;
        reserveKey = ReserveKey.publicOnly(whole.publicKey());
        whole.destroy();
    }

    /** A new signing key, and the certificate for it. */
    record NewKey(CompositeSignature.PrivateKey key, Succession certificate) {
        /**
         * Takes a second or more: not to be called under a lock.
         *
         * @param keyHash {@code KH} of the address
         * @param reserve its reserve key, from the store or from a copy
         * @param before the certificate until now, or {@code null}: SINCE is later than that of it
         */
        static NewKey create(byte[] keyHash, ReserveKey reserve, Succession before, long now, SecureRandom random) {
            CompositeSignature.PrivateKey next = CompositeSignature.generate(random);
            long since = before == null ? now : Math.max(now, before.since() + 1);
            return new NewKey(next, Succession.create(keyHash, reserve, next.publicKey(), since, random));
        }
    }

    /**
     * An address that is made anew from the copy of its reserve key: with a
     * signing key and an encryption key of its own, since those it had are not
     * in the copy.
     */
    static Identity recover(String name, ReserveKey reserve, NewKey key, int pow, MailConfig config, long now,
            SecureRandom random) {
        Identity id = new Identity(name, key.key(), key.certificate(), reserve, now, null, pow, List.of(), 0);
        id.keys.add(newKey(config, Math.max(now, key.certificate().since()), random));
        return id;
    }

    /** {@code KH}. */
    byte[] keyHash() {
        return keyHash.clone();
    }

    /**
     * Replaces the signing key, and the encryption key with it: whoever has
     * the one has the other. The encryption keys before stay, for mail that is
     * sealed to them already.
     */
    void replaceSigningKey(NewKey k, MailConfig config, long now, SecureRandom random) {
        succession = k.certificate();
        signingKey.destroy();
        signingKey = k.key();
        renewFrom(Math.max(now, succession.since()), config, random);
    }

    /** Whether {@code k} was made with the signing key of now, or later: who seals to it has seen the certificate. */
    boolean isSinceReplaced(KemKey k) {
        return succession != null && k.from() >= succession.since();
    }

    /** Proof of work asked of first-time senders (the bundle's {@code POW}, spec 8.4). */
    public int pow() {
        return pow;
    }

    /**
     * The least proof of work taken in the public mailbox of a day. After it
     * was raised, senders go on with the bundle they have for up to a day:
     * mailboxes up to the day after the new bundle was published take what the
     * one before asked for, or their mail would be lost without a word.
     */
    int powIn(long epoch) {
        return powEpoch == 0 || epoch <= powEpoch + 1 ? Math.min(pow, powBefore) : pow;
    }

    /**
     * Asks for another amount of work. It is in the bundle, and storage nodes
     * keep the bundle with the later {@code FROM}: that takes a new encryption
     * key, too.
     */
    void changePow(int pow, MailConfig config, long now, SecureRandom random) {
        powBefore = Math.min(pow, powIn(Protocol.epoch(now)));
        this.pow = pow;
        powEpoch = 0;
        keys.add(newKey(config, Math.max(now, newestKey().from() + 1), random));
    }

    /**
     * Makes a new encryption key, to be published at once. For a store that
     * comes from a backup: the published bundle may be of a key that was made
     * after it and is lost, and nodes give up a bundle only for one with a later
     * {@code FROM}. All addresses of a store get one then, so it is not that of now.
     */
    void renew(MailConfig config, long now, SecureRandom random) {
        renewFrom(now - random.nextLong(RENEW_SPREAD_MILLIS), config, random);
    }

    /** Makes a new encryption key valid from {@code from}, or from just after the newest one if that is later. */
    void renewFrom(long from, MailConfig config, SecureRandom random) {
        keys.add(newKey(config, Math.max(from, newestKey().from() + 1), random));
        published = 0;
    }

    /**
     * Whether {@code b}, found where the bundle of this address is, stands in
     * the way of the one of now: it is signed with the same key, but for an encryption key that is
     * not here, and it is not older. Mail would be sealed to that one.
     */
    boolean isHiddenBy(KeyBundle b) {
        return b.signingKey().equals(signingKey.publicKey()) && b.from() >= newestKey().from()
                && keys.stream().noneMatch(k -> Arrays.equals(k.publicKey(), b.kemPublicKey()));
    }

    int powBefore() {
        return powBefore;
    }

    long powEpoch() {
        return powEpoch;
    }

    void setPowHistory(int before, long epoch) {
        powBefore = before;
        powEpoch = epoch;
    }

    /** Whether the change of the work was not published yet. */
    boolean powUnpublished() {
        return powEpoch == 0 && powBefore != pow;
    }

    /** Notes that {@code b} was published; if there is a newer key meanwhile, that one still has to be. */
    void published(KeyBundle b, long now) {
        if (b.from() != newestKey().from()) {
            return;
        }
        published = now;
        if (powEpoch == 0 && b.pow() == pow && b.from() == newestKey().from()) {
            powEpoch = Protocol.epoch(now);
        }
    }

    /** When the bundle was last published (Unix ms), 0 if never. */
    public long published() {
        return published;
    }

    /** The encryption keys still held, oldest first. */
    public List<KemKey> keys() {
        List<KemKey> out = new ArrayList<>(keys);
        out.sort(Comparator.comparingLong(KemKey::from));
        return out;
    }

    /** The newest encryption key, the one in the published bundle. */
    public KemKey newestKey() {
        return keys().get(keys.size() - 1);
    }

    /** What was in an Email packet, and which key opened it. */
    record Opened(Fragment fragment, KemKey key) {
    }

    /**
     * Opens an Email packet with whichever of the keys it is sealed to: the
     * packet does not say which, since that would say whose it is.
     *
     * @throws DecryptionException if it is sealed to none of them
     */
    Opened open(EmailPacket e, ProtocolParams params)
            throws DecryptionException, MalformedPacketException, InvalidPacketException {
        List<KemKey> newestFirst = keys();
        java.util.Collections.reverse(newestFirst);
        for (KemKey k : newestFirst) {
            byte[] seed = k.seed();
            try {
                return new Opened(e.open(seed, params), k);
            } catch (DecryptionException ex) {
                // not this one
            } finally {
                Arrays.fill(seed, (byte) 0);
            }
        }
        throw new DecryptionException("sealed to none of our keys");
    }

    /**
     * Makes a new encryption key if one is {@link #nextDue due}, and erases keys past {@code UNTIL + RETENTION}.
     *
     * @return whether a new key was made (the bundle must be published again)
     */
    boolean rotate(MailConfig config, long now, SecureRandom random) {
        boolean made = false;
        KemKey last = newestKey();
        long due = nextDue(last, config);
        if (now >= due) {
            // as if the program had been there at that moment: all addresses come to it at the same time
            KemKey next = newKey(config, Math.max(due, last.from() + 1), random);
            if (now >= nextDue(next, config)) { // it was away for weeks
                next.erase();
                next = newKey(config, now - random.nextLong(MADE_SPREAD_MILLIS), random);
            }
            keys.add(next);
            made = true;
        }
        long retention = config.retention().toMillis();
        keys.removeIf(k -> {
            boolean gone = k.until() + retention <= now;
            if (gone) {
                k.erase();
            }
            return gone;
        });
        return made;
    }

    /** The signed key bundle for the newest key (spec 4.3). */
    public KeyBundle bundle(SecureRandom random) {
        KemKey k = newestKey();
        return succession == null
                ? KeyBundle.create(signingKey, reserveKey.hash(), k.publicKey(), k.from(), k.until(), pow, random)
                : KeyBundle.create(signingKey, succession, k.publicKey(), k.from(), k.until(), pow, random);
    }

    @Override
    public String toString() {
        return "Identity[" + name + ", " + address + "]";
    }
}
