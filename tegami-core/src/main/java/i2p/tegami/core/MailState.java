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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.crypto.InvalidAddressException;
import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.data.KeyBundle;

/**
 * The client's state between runs: identities with their keys, contacts,
 * where each mailbox was last read, and the Index entries already handled.
 * Kept in one encrypted file of {@link LocalStore}; this is the reference
 * implementation's format (spec 10 leaves it open).
 *
 * <pre>
 * "TGst" ‖ u8 version 1
 * u16 identities, each:  var16 name, var16 signing key, u8 POW, u64 published,
 *                        u16 keys, each: bytes[32] seed, u64 FROM, u64 UNTIL
 *   u16 contacts, each:  var16 address, var32 bundle (may be empty), u64 fetched,
 *                        u8 flags (1 = myPair, 2 = theirPair), [bytes[32] P, u32 FROM, u64 given],
 *                        [bytes[32] P, u32 FROM, u64 received]
 *   u16 mailboxes read,  each: bytes[32] base, u32 last epoch read
 *   u32 handled entries, each: bytes[32] KEY, u64 time
 * </pre>
 */
final class MailState {
    private static final byte[] MAGIC = {'T', 'G', 's', 't'};
    private static final int VERSION = 1;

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

        Contact contact(Address a) {
            return contacts.computeIfAbsent(a, Contact::new);
        }
    }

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
            w.var16(id.signingKey().encoded()).u8(id.pow()).u64(id.published());
            List<Identity.KemKey> keys = id.keys();
            w.u16(keys.size());
            for (Identity.KemKey k : keys) {
                w.bytes(k.seed()).u64(k.from()).u64(k.until());
            }
            w.u16(acc.contacts.size());
            for (Contact c : acc.contacts.values()) {
                w.var16(c.address().toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                w.var32(c.bundle == null ? new byte[0] : c.bundle.encode()).u64(c.bundleFetched);
                w.u8((c.myPair != null ? 1 : 0) | (c.theirPair != null ? 2 : 0));
                if (c.myPair != null) {
                    w.bytes32(c.myPair).u32(c.myPairFrom).u64(c.myPairGiven);
                }
                if (c.theirPair != null) {
                    w.bytes32(c.theirPair).u32(c.theirPairFrom).u64(c.theirPairReceived);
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

    static MailState decode(byte[] data) throws MalformedPacketException {
        ByteReader r = new ByteReader(data);
        for (byte b : MAGIC) {
            r.expect(b & 0xFF, "state magic");
        }
        r.expect(VERSION, "state version");
        MailState s = new MailState();
        int n = r.u16("identities");
        for (int i = 0; i < n; i++) {
            String name = new String(r.bytes(r.length16("name", 0xFFFF), "name"),
                    java.nio.charset.StandardCharsets.UTF_8);
            CompositeSignature.PrivateKey key = CompositeSignature.PrivateKey
                    .decode(r.bytes(r.length16("key", 0xFFFF), "key"));
            int pow = r.u8("POW");
            long published = r.u64("published");
            int nk = r.u16("keys");
            List<Identity.KemKey> keys = new ArrayList<>();
            for (int j = 0; j < nk; j++) {
                keys.add(new Identity.KemKey(r.bytes(32, "seed"), r.u64("FROM"), r.u64("UNTIL")));
            }
            Account acc = new Account(new Identity(name, key, pow, keys, published));
            int nc = r.u16("contacts");
            for (int j = 0; j < nc; j++) {
                Address a;
                try {
                    a = Address.parse(new String(r.bytes(r.length16("address", 0xFF), "address"),
                            java.nio.charset.StandardCharsets.US_ASCII));
                } catch (InvalidAddressException e) {
                    throw new MalformedPacketException("bad contact address");
                }
                Contact c = new Contact(a);
                byte[] b = r.bytes(r.length32("bundle", KeyBundle.SIZE), "bundle");
                c.bundle = b.length == 0 ? null : KeyBundle.decode(b);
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
            s.accounts.add(acc);
        }
        r.expectEnd("state");
        return s;
    }
}
