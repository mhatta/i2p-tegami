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

package i2p.tegami.dht;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.ProofOfWork;
import i2p.tegami.protocol.data.DeletionInfo;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.Succession;

/** A {@link PacketStore} in memory, for tests and simulations. */
public final class MemoryPacketStore implements PacketStore {
    private final Map<Bytes32, EmailPacket> emails = new HashMap<>();
    private final Map<Bytes32, List<IndexPacket.Entry>> index = new HashMap<>();
    private final Map<Bytes32, KeyBundle> bundles = new HashMap<>();
    private final Map<Bytes32, Succession> successions = new HashMap<>();
    private final Map<Bytes32, SuccessionMeta> successionMetas = new HashMap<>();
    private final Map<Bytes32, DeletionInfo.Entry> deletions = new HashMap<>();

    @Override
    public EmailPacket email(Bytes32 key) {
        return emails.get(key);
    }

    @Override
    public EmailMeta emailMeta(Bytes32 key) {
        EmailPacket p = emails.get(key);
        return p == null ? null : new EmailMeta(p.time(), p.dv());
    }

    @Override
    public void putEmail(EmailPacket packet) {
        emails.put(packet.key(), packet);
    }

    @Override
    public void removeEmail(Bytes32 key) {
        emails.remove(key);
    }

    @Override
    public List<Bytes32> emailKeys() {
        return new ArrayList<>(emails.keySet());
    }

    @Override
    public List<IndexPacket.Entry> index(Bytes32 mailbox) {
        List<IndexPacket.Entry> l = index.get(mailbox);
        return l == null ? List.of() : List.copyOf(l);
    }

    @Override
    public void putIndex(Bytes32 mailbox, List<IndexPacket.Entry> entries) {
        if (entries.isEmpty()) {
            index.remove(mailbox);
        } else {
            index.put(mailbox, List.copyOf(entries));
        }
    }

    @Override
    public List<Bytes32> mailboxes() {
        return new ArrayList<>(index.keySet());
    }

    @Override
    public KeyBundle bundle(Bytes32 bkey) {
        return bundles.get(bkey);
    }

    @Override
    public BundleMeta bundleMeta(Bytes32 bkey) {
        KeyBundle b = bundles.get(bkey);
        return b == null ? null : new BundleMeta(b.from(), b.until());
    }

    @Override
    public void putBundle(KeyBundle bundle) {
        bundles.put(bundle.bkey(), bundle);
    }

    @Override
    public void removeBundle(Bytes32 bkey) {
        bundles.remove(bkey);
    }

    @Override
    public List<Bytes32> bundleKeys() {
        return new ArrayList<>(bundles.keySet());
    }

    @Override
    public Succession succession(Bytes32 bkey) {
        return successions.get(bkey);
    }

    @Override
    public SuccessionMeta successionMeta(Bytes32 bkey) {
        return successionMetas.get(bkey);
    }

    @Override
    public void putSuccession(Bytes32 bkey, Succession s, ProofOfWork work, long stored) {
        successions.put(bkey, s);
        successionMetas.put(bkey, new SuccessionMeta(s.hash(), s.since(), work, stored));
    }

    @Override
    public void removeSuccession(Bytes32 bkey) {
        successions.remove(bkey);
        successionMetas.remove(bkey);
    }

    @Override
    public List<Bytes32> successionKeys() {
        return new ArrayList<>(successions.keySet());
    }

    @Override
    public DeletionInfo.Entry deletion(Bytes32 key) {
        return deletions.get(key);
    }

    @Override
    public void putDeletion(DeletionInfo.Entry entry) {
        deletions.put(entry.key(), entry);
    }

    @Override
    public void removeDeletion(Bytes32 key) {
        deletions.remove(key);
    }

    @Override
    public List<Bytes32> deletionKeys() {
        return new ArrayList<>(deletions.keySet());
    }
}
