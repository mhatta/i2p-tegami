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

import java.util.List;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.ProofOfWork;
import i2p.tegami.protocol.data.DeletionInfo;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.Succession;

/**
 * Where a storage node keeps what it holds for the DHT: Email packets, the
 * entries of each mailbox's Index, key bundles and deletion records. Only
 * storage; the rules are in {@link LocalStorage}, which also serialises
 * access, so implementations need not be thread safe.
 */
public interface PacketStore {
    /** What is needed about an Email packet without reading it. */
    record EmailMeta(long time, Bytes32 dv) {
    }

    /** What is needed about a key bundle without reading it. */
    record BundleMeta(long from, long until) {
    }

    EmailPacket email(Bytes32 key);

    EmailMeta emailMeta(Bytes32 key);

    void putEmail(EmailPacket packet);

    void removeEmail(Bytes32 key);

    List<Bytes32> emailKeys();

    /** The entries of a mailbox, in the order stored; empty if none. */
    List<IndexPacket.Entry> index(Bytes32 mailbox);

    /** Replaces a mailbox's entries; an empty list removes the mailbox. */
    void putIndex(Bytes32 mailbox, List<IndexPacket.Entry> entries);

    List<Bytes32> mailboxes();

    KeyBundle bundle(Bytes32 bkey);

    BundleMeta bundleMeta(Bytes32 bkey);

    void putBundle(KeyBundle bundle);

    void removeBundle(Bytes32 bkey);

    List<Bytes32> bundleKeys();

    /** A certificate without the certificate itself: {@code HC}, SINCE, the work that came with it, when it was last stored. */
    record SuccessionMeta(Bytes32 hash, long since, ProofOfWork work, long stored) {
    }

    /** The certificate for a replaced signing key at {@code bkey}, or {@code null}. */
    Succession succession(Bytes32 bkey);

    SuccessionMeta successionMeta(Bytes32 bkey);

    void putSuccession(Bytes32 bkey, Succession s, ProofOfWork work, long stored);

    void removeSuccession(Bytes32 bkey);

    List<Bytes32> successionKeys();

    DeletionInfo.Entry deletion(Bytes32 key);

    void putDeletion(DeletionInfo.Entry entry);

    void removeDeletion(Bytes32 key);

    List<Bytes32> deletionKeys();
}
