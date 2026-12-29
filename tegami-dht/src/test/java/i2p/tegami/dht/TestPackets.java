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

import java.security.SecureRandom;
import java.util.Random;

import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.crypto.XWing;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.ProofOfWork;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.data.EmailPacket;
import i2p.tegami.protocol.data.Fragment;
import i2p.tegami.protocol.data.IndexPacket;
import i2p.tegami.protocol.data.KeyBundle;
import i2p.tegami.protocol.data.Succession;
import i2p.tegami.protocol.data.SuccessionPart;

/** Packets and destinations for the DHT tests. */
final class TestPackets {
    static final SecureRandom R = new SecureRandom();
    static final ProtocolParams P = ProtocolParams.DEFAULT;
    static final byte[] KEM = XWing.generateKeyPair(R).publicKey();
    static final long T0 = 1_797_400_000_000L;
    static final long DAY = 86_400_000L;

    private TestPackets() {
    }

    /** An Email packet and the DA that deletes it. */
    record Mail(EmailPacket packet, Bytes32 da) {
        Bytes32 key() {
            return packet.key();
        }

        IndexPacket entry(Bytes32 mbx) {
            return IndexPacket.forStore(mbx, packet.key(), packet.dv(),
                    ProofOfWork.compute(mbx, packet.key(), Protocol.POW_FLOOR));
        }
    }

    static Mail mail() {
        Bytes32 da = Bytes32.random(R);
        Fragment f = new Fragment(Bytes32.random(R), da, 1, 2, null, 0, new byte[200]);
        return new Mail(EmailPacket.seal(f, KEM, P, R).withWork(Protocol.POW_FLOOR), da);
    }

    static KeyBundle bundle(CompositeSignature.PrivateKey id, long from) {
        return KeyBundle.create(id, new byte[32], KEM, from, from + 30 * DAY, 0, R).withWork(Protocol.BUNDLE_POW);
    }

    /** An identity that has replaced its signing key at {@code since}. */
    static final class Replaced {
        final CompositeSignature.PrivateKey first = CompositeSignature.generate(R);
        final CompositeSignature.PrivateKey second = CompositeSignature.generate(R);
        final i2p.tegami.crypto.ReserveKey reserve = i2p.tegami.crypto.ReserveKey.generate(R);
        final Succession certificate;

        Replaced(long since) {
            certificate = certificate(second.publicKey(), since);
        }

        Succession certificate(CompositeSignature.PublicKey key, long since) {
            return Succession.create(i2p.tegami.crypto.Address.keyHash(first.publicKey()), reserve, key, since, R);
        }

        /** Signed with the first key, as its owner did before, and whoever stole it does. */
        KeyBundle before(long from) {
            return KeyBundle.create(first, reserve.hash(), KEM, from, from + 30 * DAY, 0, R)
                    .withWork(Protocol.BUNDLE_POW);
        }

        KeyBundle after(long from) {
            return KeyBundle.create(second, certificate, KEM, from, from + 30 * DAY, 0, R)
                    .withWork(Protocol.BUNDLE_POW);
        }
    }

    static java.util.List<SuccessionPart> parts(Succession s) {
        ProofOfWork w = ProofOfWork.computeBundle(KeyBundle.bkey(s.address().hash()), s.since(), Protocol.BUNDLE_POW);
        return s.parts().stream().map(p -> p.withWork(w)).toList();
    }

    static I2PDestination destination(Random random) {
        byte[] pub = new byte[32];
        random.nextBytes(pub);
        return I2PDestination.build(pub, 0, (byte) random.nextInt());
    }
}
