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

package i2p.tegami.protocol.comm;

import java.security.SecureRandom;

import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;

/**
 * {@code R}: relay request (spec 8.3). {@code SLEN u32 ‖ SEALED ‖ TPAD}, where
 * {@code SEALED} is one sealed {@link i2p.tegami.protocol.relay.RelayLayer} and
 * {@code TPAD} random bytes that bring the packet to {@code RELAY_SIZE}.
 */
public record RelayRequest(Bytes32 cid, byte[] sealed, byte[] padding) implements CommPacket {
    public RelayRequest {
        sealed = sealed.clone();
        padding = padding.clone();
    }

    /**
     * A relay request padded with random bytes to {@code RELAY_SIZE}, or unpadded
     * while {@code RELAY_SIZE} is undecided (0).
     */
    public static RelayRequest padded(Bytes32 cid, byte[] sealed, ProtocolParams params, SecureRandom random) {
        int size = HEADER_SIZE + 4 + sealed.length;
        int target = params.relaySize();
        if (target > 0 && size > target) {
            throw new IllegalArgumentException("relay layer of " + size + " bytes exceeds RELAY_SIZE " + target);
        }
        byte[] pad = new byte[target > 0 ? target - size : 0];
        random.nextBytes(pad);
        return new RelayRequest(cid, sealed, pad);
    }

    /** A relay request to be put inside another layer: padded by the relay that sends it on. */
    public static RelayRequest unpadded(Bytes32 cid, byte[] sealed) {
        return new RelayRequest(cid, sealed, new byte[0]);
    }

    /** This request with a new CID and fresh random padding to {@code RELAY_SIZE}, as a relay sends it on (spec 8.3). */
    public RelayRequest repadded(Bytes32 newCid, ProtocolParams params, SecureRandom random) {
        return padded(newCid, sealed, params, random);
    }

    @Override
    public byte[] sealed() {
        return sealed.clone();
    }

    @Override
    public byte[] padding() {
        return padding.clone();
    }

    @Override
    public byte type() {
        return TYPE_RELAY;
    }

    @Override
    public void writeBody(ByteWriter w) {
        w.var32(sealed).bytes(padding);
    }

    static RelayRequest readBody(ByteReader r, Bytes32 cid) throws MalformedPacketException {
        int slen = r.length32("SLEN", Protocol.MAX_DGRAM);
        byte[] sealed = r.bytes(slen, "SEALED");
        return new RelayRequest(cid, sealed, r.rest());
    }
}
