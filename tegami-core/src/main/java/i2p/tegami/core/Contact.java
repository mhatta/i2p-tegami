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

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.Succession;

/**
 * What an identity knows about one correspondent: their cached key bundle
 * and the private mailbox secrets in both directions (spec 9.1, 9.2).
 *
 * <ul>
 * <li>{@code myPair}: {@code P_me,them}, made by us for this contact and
 * sent in every signed mail to them; we watch {@code MBX_pair(myPair, d)}.</li>
 * <li>{@code theirPair}: {@code P_them,me}, received in their signed mail;
 * we send to {@code MBX_pair(theirPair, d)} while it is fresh.</li>
 * </ul>
 * Not thread safe; {@link MailClient} guards it.
 */
public final class Contact {
    private final Address address;
    KeyBundle bundle;
    long bundleFetched;
    Bytes32 myPair;
    long myPairFrom;
    long myPairGiven;
    Bytes32 theirPair;
    long theirPairFrom;
    long theirPairReceived;
    /** The certificate of the last signing key known of them, or {@code null} if they never replaced it. */
    Successor successor;

    Contact(Address address) {
        this.address = address;
    }

    public Address address() {
        return address;
    }

    /**
     * What is kept of a certificate that was checked: {@code HC}, SINCE and the
     * hash of the signing key. Any number of people can send certificates, and
     * whole ones would fill the state.
     */
    record Successor(Bytes32 hash, long since, Bytes32 key) {
        static Successor of(Succession s) {
            return new Successor(s.hash(), s.since(), keyOf(s.signingKey()));
        }

        static Bytes32 keyOf(CompositeSignature.PublicKey k) {
            return Bytes32.of(Address.keyHash(k));
        }
    }

    /** Whether they are known to have replaced their signing key. */
    public boolean replacedKey() {
        return successor != null;
    }

    /** Takes note of a certificate that was checked; false if a later one is known. */
    boolean learn(Succession s) {
        if (successor != null && s.since() < successor.since()) {
            return false;
        }
        if (successor == null || !successor.hash().equals(s.hash())) {
            successor = Successor.of(s);
            if (bundle != null && !s.hash().equals(bundle.succession())) {
                bundle = null; // of the key before
                bundleFetched = 0;
            }
        }
        return true;
    }

    /** Whether {@code hc} is the certificate known of them, and {@code key} the signing key it names. */
    boolean knows(Bytes32 hc, CompositeSignature.PublicKey key) {
        return successor != null && successor.hash().equals(hc) && successor.key().equals(Successor.keyOf(key));
    }

    /** Whether mail to this contact goes to their private mailbox now (spec 9.1). */
    public boolean usesPrivateMailbox(MailConfig config, long now) {
        return theirPair != null && now - theirPairReceived <= config.pairValid().toMillis()
                && Protocol.epoch(now) >= theirPairFrom;
    }

    /**
     * Whether all that is kept of this contact is out of use: neither side
     * uses a private mailbox of the other any more, and the key bundle was
     * fetched long ago. Then nothing is lost with it. One who has replaced the
     * signing key is kept, or the old one would count again.
     */
    boolean outOfUse(MailConfig config, long now) {
        long valid = config.pairValid().toMillis();
        return successor == null && !watchesMyPair(config, now) && (theirPair == null || now - theirPairReceived > valid)
                && (bundle == null || now - bundleFetched > valid);
    }

    /** Whether this is someone who wrote to us and got no signed mail from us: anyone can become that. */
    boolean onlyWrote() {
        return myPair == null && bundle == null;
    }

    /** Whether we still watch the private mailbox we gave this contact (spec 9.1). */
    boolean watchesMyPair(MailConfig config, long now) {
        return myPair != null
                && now - myPairGiven <= config.pairValid().toMillis() + config.retention().toMillis();
    }
}
