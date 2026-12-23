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

package i2p.tegami.protocol.relay;

import java.security.SecureRandom;

import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.DecryptionException;
import i2p.tegami.crypto.Labels;
import i2p.tegami.crypto.Seal;
import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.comm.CommPacket;
import i2p.tegami.protocol.comm.CommPackets;
import i2p.tegami.protocol.comm.DeletionQuery;
import i2p.tegami.protocol.comm.EmailDeleteRequest;
import i2p.tegami.protocol.comm.FetchRequest;
import i2p.tegami.protocol.comm.IndexDeleteRequest;
import i2p.tegami.protocol.comm.RelayRequest;
import i2p.tegami.protocol.comm.StoreRequest;

/**
 * One layer of a relay request, {@code LAYER} (spec 8.3).
 *
 * <pre>
 * ACTION u8 (1 forward, 2 execute) ‖ DLY u32 ‖ NLEN u16 ‖ NEXT ‖ ILEN u32 ‖ INNER
 * SEALED = Seal(NKEMPK, "tegami/relay/v1", "R" ‖ 0x01, LAYER)
 * </pre>
 *
 * With ACTION 1, {@code NEXT} is the next relay and {@code INNER} an {@code R};
 * with ACTION 2, {@code NLEN = 0} and {@code INNER} is an {@code S}, {@code Y},
 * {@code D}, {@code X} or {@code G}.
 *
 * @param action       {@link #FORWARD} or {@link #EXECUTE}
 * @param delaySeconds {@code DLY}
 * @param next         the next relay for ACTION 1, {@code null} for ACTION 2
 * @param inner        the packet to send or execute
 */
public record RelayLayer(int action, long delaySeconds, I2PDestination next, CommPacket inner) {
    public static final int FORWARD = 1;
    public static final int EXECUTE = 2;

    private static final byte[] AAD = {CommPacket.TYPE_RELAY, Protocol.VERSION};

    public RelayLayer {
        if (delaySeconds < 0 || delaySeconds > 0xFFFF_FFFFL) {
            throw new IllegalArgumentException("DLY is u32");
        }
        String problem = check(action, next, inner);
        if (problem != null) {
            throw new IllegalArgumentException(problem);
        }
    }

    private static String check(int action, I2PDestination next, CommPacket inner) {
        if (action == FORWARD) {
            if (next == null) {
                return "ACTION 1 needs NEXT";
            }
            if (!(inner instanceof RelayRequest)) {
                return "ACTION 1 must carry an R";
            }
        } else if (action == EXECUTE) {
            if (next != null) {
                return "ACTION 2 must have NLEN = 0";
            }
            if (!(inner instanceof StoreRequest || inner instanceof DeletionQuery
                    || inner instanceof EmailDeleteRequest || inner instanceof IndexDeleteRequest
                    || inner instanceof FetchRequest)) {
                return "ACTION 2 must carry S, Y, D, X or G";
            }
        } else {
            return "unknown ACTION " + action;
        }
        return null;
    }

    /** A layer that tells the relay to forward {@code inner} to {@code next}. */
    public static RelayLayer forward(long delaySeconds, I2PDestination next, RelayRequest inner) {
        return new RelayLayer(FORWARD, delaySeconds, next, inner);
    }

    /** A layer that tells the relay to execute {@code inner} against the DHT. */
    public static RelayLayer execute(long delaySeconds, CommPacket inner) {
        return new RelayLayer(EXECUTE, delaySeconds, null, inner);
    }

    public byte[] encode() {
        byte[] nextBytes = next == null ? new byte[0] : next.encoded();
        return new ByteWriter(1024).u8(action).u32(delaySeconds).var16(nextBytes).var32(inner.encode())
                .toByteArray();
    }

    public static RelayLayer decode(byte[] data, ProtocolParams params) throws MalformedPacketException {
        ByteReader r = new ByteReader(data);
        int action = r.u8("ACTION");
        long dly = r.u32("DLY");
        int nlen = r.length16("NLEN", I2PDestination.LENGTH);
        I2PDestination next = nlen == 0 ? null : I2PDestination.parse(r.bytes(nlen, "NEXT"));
        int ilen = r.length32("ILEN", Protocol.MAX_DGRAM);
        // an inner R is padded to RELAY_SIZE only when the relay sends it on
        CommPacket inner = CommPackets.decode(r.bytes(ilen, "INNER"), params.unpadded());
        r.expectEnd("relay layer");
        String problem = check(action, next, inner);
        if (problem != null) {
            throw new MalformedPacketException(problem);
        }
        return new RelayLayer(action, dly, next, inner);
    }

    /** {@code Seal(NKEMPK, "tegami/relay/v1", "R" ‖ 0x01, LAYER)}. */
    public byte[] seal(byte[] relayKemPublicKey, SecureRandom random) {
        return Seal.seal(relayKemPublicKey, Labels.RELAY, AAD.clone(), encode(), random);
    }

    /** {@link #seal} with a fixed X-Wing {@code eseed}, for test vectors only. */
    public byte[] sealDerand(byte[] relayKemPublicKey, byte[] eseed) {
        return Seal.sealDerand(relayKemPublicKey, Labels.RELAY, AAD.clone(), encode(), eseed);
    }

    /** Opens one layer with the relay's node key. */
    public static RelayLayer open(byte[] relayKemSeed, byte[] sealed, ProtocolParams params)
            throws DecryptionException, MalformedPacketException {
        byte[] layer = Seal.open(relayKemSeed, Labels.RELAY, AAD.clone(), sealed);
        try {
            return decode(layer, params);
        } finally {
            Bytes.zeroize(layer);
        }
    }
}
