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

package i2p.tegami.protocol;

import i2p.tegami.crypto.Seal;

/**
 * Protocol values that the specification still marks as pending (spec section 13).
 * They are fixed by measurement in later milestones; until then every node of a
 * network must use the same values, normally {@link #DEFAULT}.
 *
 * @param emailSize       {@code EMAIL_SIZE}: length of every Email packet (7.1)
 * @param maxFragments    {@code MAX_FRAGMENTS}: largest {@code NFR} (7.2)
 * @param pubMaxFragments {@code PUB_MAX_FRAGMENTS}: largest {@code NFR} for a public mailbox (8.4)
 * @param maxRetHops      {@code MAX_RET_HOPS}: blocks in a return path (8.3)
 * @param relaySize       {@code RELAY_SIZE}: length of every relay packet, or 0 while undecided (8.3)
 */
public record ProtocolParams(int emailSize, int maxFragments, int pubMaxFragments, int maxRetHops, int relaySize) {

    /** Header of an Email packet before {@code SEALED}: TYPE, VER, KEY, TIME, DV, RAND, POW, SLEN. */
    public static final int EMAIL_HEADER_SIZE = 1 + 1 + 32 + 8 + 32 + 8 + ProofOfWork.SIZE + 4; // 96

    /** The current proposals of the specification. */
    public static final ProtocolParams DEFAULT = new ProtocolParams(8192, 3000, 16, 4, 16_384);

    /** The same, with no fixed relay size: how a relay reads the inner packet of a layer, padded only when it is sent on. */
    public ProtocolParams unpadded() {
        return new ProtocolParams(emailSize, maxFragments, pubMaxFragments, maxRetHops, 0);
    }

    public ProtocolParams {
        if (emailSize < EMAIL_HEADER_SIZE + Seal.OVERHEAD + 512 || emailSize > Protocol.MAX_DGRAM - 1024) {
            throw new IllegalArgumentException("emailSize out of range: " + emailSize);
        }
        if (maxFragments < 1 || maxFragments > 0xFFFF) {
            throw new IllegalArgumentException("maxFragments out of range: " + maxFragments);
        }
        if (pubMaxFragments < 1 || pubMaxFragments > maxFragments) {
            throw new IllegalArgumentException("pubMaxFragments out of range: " + pubMaxFragments);
        }
        if (maxRetHops < 1 || maxRetHops > 16) {
            throw new IllegalArgumentException("maxRetHops out of range: " + maxRetHops);
        }
        if (relaySize < 0 || relaySize > Protocol.MAX_DGRAM) {
            throw new IllegalArgumentException("relaySize out of range: " + relaySize);
        }
    }

    /** Size of the fragment {@code U} inside an Email packet: {@code EMAIL_SIZE − 96 − 1,136}. */
    public int fragmentSize() {
        return emailSize - EMAIL_HEADER_SIZE - Seal.OVERHEAD;
    }
}
