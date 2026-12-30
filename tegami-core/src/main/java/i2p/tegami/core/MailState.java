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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.crypto.InvalidAddressException;
import i2p.tegami.crypto.ReserveKey;
import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.Succession;

/**
 * The client's state between runs: identities with their keys, contacts,
 * where each mailbox was last read, and the Index entries already handled.
 * Kept in one encrypted file of {@link LocalStore}; this is the reference
 * implementation's format (spec 10 leaves it open).
 *
 * <pre>
 * "TGst" ‖ u8 version 5
 * u16 identities, each:  var16 name, var16 signing key, bytes[32] reserve seed, bytes[48] reserve public key,
 *                        var16 old address (version 1; may be empty), u8 POW, u8 POW before, u32 the day POW was published,
 *                        u64 published,
 *                        u16 keys, each: bytes[32] seed, u64 FROM, u64 UNTIL
 *   u16 contacts, each:  var16 address, var32 bundle (may be empty), u64 fetched,
 *                        u8 flags (1 = myPair, 2 = theirPair, 4 = replaced, 8 = shown), [bytes[32] P, u32 FROM, u64 given],
 *                        [bytes[32] P, u32 FROM, u64 received], [bytes[32] HC, u64 SINCE, bytes[32] key hash],
 *                        [bytes[32] HC of ours that they know, u64 FROM of the bundle they had then],
 *                        u8 mailboxes offered before, each: bytes[32] P, u32 FROM, u64 until
 *   u16 mailboxes read,  each: bytes[32] base, u32 last epoch read
 *   u32 handled entries, each: bytes[32] KEY, u64 time
 * </pre>
 *
 * Version 4, written by 0.5.3, had neither the last flag nor the mailboxes offered before; version 3, by
 * 0.5.0 to 0.5.2, no certificates either. Version 2, written by 0.4.0, had POW alone. Version 1, written until 0.3.0, had no reserve keys and no old address.
 * Reading it gives each identity a reserve key, and with it a new address;
 * what is known of contacts and mailboxes belongs to the old addresses and is
 * dropped.
 */
final class MailState {
    private static final byte[] MAGIC = {'T', 'G', 's', 't'};
    private static final int VERSION = 5;
    private static final int VERSION_4 = 4;
    private static final int VERSION_3 = 3;
    private static final int VERSION_2 = 2;
    private static final int VERSION_1 = 1;

    /** Far below the 65,535 that the file can hold. */
    static final int MAX_CONTACTS = 10_000;

    /** Per-identity data. */
    static final class Account {
        final Identity identity;
        final Map<Address, Contact> contacts = new LinkedHashMap<>();
        /** Mailbox base (AH for the public one, P for a private one) → last epoch read. */
        final Map<Bytes32, Long> lastEpoch = new LinkedHashMap<>();
        /** Index entry KEY → when it was handled; kept for RETENTION. */
        final Map<Bytes32, Long> handled = new LinkedHashMap<>();

        Account(Identity identity) {
            this.identity = identity;
        }

        /**
         * What is known of {@code a}, or a new entry. Whoever writes a signed
         * mail gets one, and can do so under any number of addresses: from
         * {@link #MAX_CONTACTS} on, the one heard of longest ago makes room,
         * of those the user has never written to, and first of those who never
         * replaced their key: with the note of that, the old one would count again.
         */
        Contact contact(Address a) {
            Contact c = contacts.get(a);
            if (c == null) {
                if (contacts.size() >= MAX_CONTACTS) {
                    contacts.values().stream().filter(Contact::onlyWrote)
                            .min(java.util.Comparator.comparing(Contact::replacedKey)
                                    .thenComparingLong(x -> x.theirPairReceived))
                            .ifPresent(x -> contacts.remove(x.address()));
                }
                c = new Contact(a);
                contacts.put(a, c);
            }
            return c;
        }
    }

    /** Whether this was read from version 1, and has to be written. */
    boolean converted;
    final List<Account> accounts = new ArrayList<>();

    Account account(Address a) {
        for (Account x : accounts) {
            if (x.identity.address().equals(a)) {
                return x;
            }
        }
        return null;
    }

    byte[] encode() {
        ByteWriter w = new ByteWriter().bytes(MAGIC).u8(VERSION).u16(accounts.size());
        for (Account acc : accounts) {
            Identity id = acc.identity;
            w.var16(id.name().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            w.var16(id.signingKey().encoded());
            w.var32(id.succession() == null ? new byte[0] : id.succession().encode());
            w.var16(id.hasReserveKey() ? id.reserveKey().seed() : new byte[0]).bytes(id.reserveKey().publicKey());
            w.u64(id.copied());
            w.var16(id.oldAddress() == null ? new byte[0]
                    : id.oldAddress().toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            w.u8(id.pow()).u8(id.powBefore()).u32(id.powEpoch()).u64(id.published());
            List<Identity.KemKey> keys = id.keys();
            w.u16(keys.size());
            for (Identity.KemKey k : keys) {
                w.bytes(k.seed()).u64(k.from()).u64(k.until());
            }
            w.u16(acc.contacts.size());
            for (Contact c : acc.contacts.values()) {
                w.var16(c.address().toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                w.var32(c.bundle == null ? new byte[0] : c.bundle.encode()).u64(c.bundleFetched);
                w.u8((c.myPair != null ? 1 : 0) | (c.theirPair != null ? 2 : 0) | (c.successor != null ? 4 : 0)
                        | (c.shown != null ? 8 : 0));
                if (c.myPair != null) {
                    w.bytes32(c.myPair).u32(c.myPairFrom).u64(c.myPairGiven);
                }
                if (c.theirPair != null) {
                    w.bytes32(c.theirPair).u32(c.theirPairFrom).u64(c.theirPairReceived);
                }
                if (c.successor != null) {
                    w.bytes32(c.successor.hash()).u64(c.successor.since()).bytes32(c.successor.key());
                }
                if (c.shown != null) {
                    w.bytes32(c.shown).u64(c.shownFor);
                }
                w.u8(c.retired.size());
                for (Contact.Retired x : c.retired) {
                    w.bytes32(x.pair()).u32(x.from()).u64(x.until());
                }
            }
            w.u16(acc.lastEpoch.size());
            for (Map.Entry<Bytes32, Long> e : acc.lastEpoch.entrySet()) {
                w.bytes32(e.getKey()).u32(e.getValue());
            }
            w.u32(acc.handled.size());
            for (Map.Entry<Bytes32, Long> e : acc.handled.entrySet()) {
                w.bytes32(e.getKey()).u64(e.getValue());
            }
        }
        return w.toByteArray();
    }

    /** Whether a later version of this program wrote it. */
    static boolean isNewer(byte[] data) {
        return data.length > MAGIC.length && java.util.Arrays.equals(java.util.Arrays.copyOf(data, MAGIC.length), MAGIC)
                && (data[MAGIC.length] & 0xFF) > VERSION;
    }

    /** @param random makes the reserve keys that version 1 does not have */
    static MailState decode(byte[] data, SecureRandom random) throws MalformedPacketException {
        ByteReader r = new ByteReader(data);
        for (byte b : MAGIC) {
            r.expect(b & 0xFF, "state magic");
        }
        int version = r.u8("state version");
        if (version != VERSION && version != VERSION_4 && version != VERSION_3 && version != VERSION_2 && version != VERSION_1) {
            throw new MalformedPacketException("unknown state version " + version);
        }
        MailState s = new MailState();
        s.converted = version == VERSION_1;
        int n = r.u16("identities");
        for (int i = 0; i < n; i++) {
            String name = new String(r.bytes(r.length16("name", 0xFFFF), "name"),
                    java.nio.charset.StandardCharsets.UTF_8);
            CompositeSignature.PrivateKey key = CompositeSignature.PrivateKey
                    .decode(r.bytes(r.length16("key", 0xFFFF), "key"));
            ReserveKey reserve;
            Succession succession = null;
            long copied = 0;
            Address old;
            if (s.converted) {
                reserve = ReserveKey.generate(random);
                old = Address.oldOf(key.publicKey());
            } else {
                if (version >= VERSION_4) {
                    byte[] c = r.bytes(r.length32("certificate", Succession.SIZE), "certificate");
                    succession = c.length == 0 ? null : Succession.decode(c);
                }
                int seedSize = version >= VERSION_4 ? r.length16("reserve seed", ReserveKey.SEED_SIZE)
                        : ReserveKey.SEED_SIZE;
                byte[] seed = r.bytes(seedSize, "reserve seed");
                byte[] rpk = r.bytes(ReserveKey.PUBLIC_KEY_SIZE, "RPK");
                reserve = seedSize == 0 ? ReserveKey.publicOnly(rpk) : ReserveKey.of(seed, rpk);
                copied = version >= VERSION_4 ? r.u64("copied") : 0;
                byte[] o = r.bytes(r.length16("old address", 0xFF), "old address");
                old = o.length == 0 ? null : address(o);
            }
            int pow = r.u8("POW");
            int powBefore = version >= VERSION_3 ? r.u8("POW before") : pow;
            long powEpoch = version >= VERSION_3 ? r.u32("POW epoch") : 0;
            long published = r.u64("published");
            int nk = r.u16("keys");
            List<Identity.KemKey> keys = new ArrayList<>();
            for (int j = 0; j < nk; j++) {
                keys.add(new Identity.KemKey(r.bytes(32, "seed"), r.u64("FROM"), r.u64("UNTIL")));
            }
            Account acc = new Account(new Identity(name, key, succession, reserve, copied, old, pow, keys,
                    s.converted ? 0 : published));
            acc.identity.setPowHistory(powBefore, powEpoch);
            int nc = r.u16("contacts");
            for (int j = 0; j < nc; j++) {
                Address a = address(r.bytes(r.length16("address", 0xFF), "address"));
                Contact c = new Contact(a);
                byte[] b = r.bytes(r.length32("bundle", KeyBundle.SIZE_REPLACED), "bundle");
                try {
                    c.bundle = b.length == 0 || s.converted ? null : KeyBundle.decode(b);
                } catch (MalformedPacketException e) {
                    c.bundle = null; // of another version of the protocol: fetched again when it is needed
                }
                c.bundleFetched = r.u64("fetched");
                int flags = r.u8("flags");
                if ((flags & 1) != 0) {
                    c.myPair = r.bytes32("myPair");
                    c.myPairFrom = r.u32("myPairFrom");
                    c.myPairGiven = r.u64("myPairGiven");
                }
                if ((flags & 2) != 0) {
                    c.theirPair = r.bytes32("theirPair");
                    c.theirPairFrom = r.u32("theirPairFrom");
                    c.theirPairReceived = r.u64("theirPairReceived");
                }
                if ((flags & 4) != 0) {
                    c.successor = new Contact.Successor(r.bytes32("HC"), r.u64("SINCE"), r.bytes32("key"));
                }
                if ((flags & 8) != 0) {
                    c.shown = r.bytes32("shown HC");
                    c.shownFor = r.u64("shown for");
                }
                int retired = version >= VERSION ? r.u8("mailboxes before") : 0;
                for (int x = 0; x < retired; x++) {
                    c.retired.add(new Contact.Retired(r.bytes32("P"), r.u32("PAIRFROM"), r.u64("until")));
                }
                acc.contacts.put(a, c);
            }
            int ne = r.u16("mailboxes");
            for (int j = 0; j < ne; j++) {
                acc.lastEpoch.put(r.bytes32("base"), r.u32("epoch"));
            }
            long nh = r.u32("handled");
            for (long j = 0; j < nh; j++) {
                acc.handled.put(r.bytes32("KEY"), r.u64("time"));
            }
            if (s.converted) {
                acc.contacts.clear();
                acc.lastEpoch.clear();
                acc.handled.clear();
            }
            s.accounts.add(acc);
        }
        r.expectEnd("state");
        return s;
    }

    private static Address address(byte[] ascii) throws MalformedPacketException {
        try {
            return Address.parseAny(new String(ascii, java.nio.charset.StandardCharsets.US_ASCII));
        } catch (InvalidAddressException e) {
            throw new MalformedPacketException("bad address");
        }
    }
}
