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
import java.util.List;

import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.DecryptionException;
import i2p.tegami.crypto.Labels;
import i2p.tegami.crypto.Seal;
import i2p.tegami.crypto.SymSeal;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;

/**
 * Return paths of fetch-on-behalf (spec 8.3).
 *
 * <pre>
 * RET     = BLOCK_1 ‖ … ‖ BLOCK_MAX_RET_HOPS        unused blocks are random
 * BLOCK_i = Seal(NKEMPK_i, "tegami/ret/v1", "K" ‖ 0x01, HOP_i)   = 1,584 bytes
 * </pre>
 *
 * A relay that receives a {@code K} opens the first block, wraps {@code DATA} in
 * {@code SymSeal(K_i, "tegami/ret-layer/v1", empty, DATA)}, drops the first block,
 * appends a random block, and sends the result on. Every block position looks
 * the same to every relay, so a relay cannot tell how far along the path it is.
 */
public final class ReturnPath {
    public static final int BLOCK_SIZE = Seal.OVERHEAD + ReturnHop.SIZE; // 1,584

    private static final byte[] AAD = {'K', Protocol.VERSION};
    private static final byte[] NO_AAD = new byte[0];

    private ReturnPath() {
    }

    /** {@code MAX_RET_HOPS × 1,584}. */
    public static int size(ProtocolParams params) {
        return params.maxRetHops() * BLOCK_SIZE;
    }

    /** One hop of a path being built: the relay's {@code NKEMPK} and what it should learn. */
    public record Leg(byte[] relayKemPublicKey, ReturnHop hop) {
        public Leg {
            relayKemPublicKey = relayKemPublicKey.clone();
        }

        @Override
        public byte[] relayKemPublicKey() {
            return relayKemPublicKey.clone();
        }
    }

    /** Builds {@code RET}. The last leg must have {@code FINAL} set and point to the owner. */
    public static byte[] build(List<Leg> legs, ProtocolParams params, SecureRandom random) {
        checkLegs(legs, params);
        byte[] out = new byte[size(params)];
        random.nextBytes(out);
        for (int i = 0; i < legs.size(); i++) {
            Leg l = legs.get(i);
            byte[] block = Seal.seal(l.relayKemPublicKey, Labels.RET, AAD.clone(), l.hop().encode(), random);
            System.arraycopy(block, 0, out, i * BLOCK_SIZE, BLOCK_SIZE);
        }
        return out;
    }

    /**
     * Deterministic {@link #build}, for test vectors only.
     *
     * @param eseeds one X-Wing {@code eseed} per leg
     * @param filler the bytes for unused blocks, {@code size(params)} long (only the unused tail is used)
     */
    public static byte[] buildDerand(List<Leg> legs, ProtocolParams params, List<byte[]> eseeds, byte[] filler) {
        checkLegs(legs, params);
        if (eseeds.size() != legs.size() || filler.length != size(params)) {
            throw new IllegalArgumentException("one eseed per leg and a full-size filler are needed");
        }
        byte[] out = filler.clone();
        for (int i = 0; i < legs.size(); i++) {
            Leg l = legs.get(i);
            byte[] block = Seal.sealDerand(l.relayKemPublicKey, Labels.RET, AAD.clone(), l.hop().encode(),
                    eseeds.get(i));
            System.arraycopy(block, 0, out, i * BLOCK_SIZE, BLOCK_SIZE);
        }
        return out;
    }

    private static void checkLegs(List<Leg> legs, ProtocolParams params) {
        if (legs.isEmpty() || legs.size() > params.maxRetHops()) {
            throw new IllegalArgumentException("a return path has 1.." + params.maxRetHops() + " hops");
        }
        for (int i = 0; i < legs.size(); i++) {
            if (legs.get(i).hop().last() != (i == legs.size() - 1)) {
                throw new IllegalArgumentException("only the last hop has FINAL set");
            }
        }
    }

    /**
     * What a relay sends on after processing a {@code K}.
     *
     * @param hop        the opened {@code HOP_i}: where to send and how long to wait
     * @param returnPath the shifted {@code RET}
     * @param data       {@code DATA'}
     */
    public record Processed(ReturnHop hop, byte[] returnPath, byte[] data) {
    }

    /** A relay's processing of a {@code K} (spec 8.3, MUST). */
    public static Processed process(byte[] relayKemSeed, byte[] returnPath, byte[] data, ProtocolParams params,
            SecureRandom random) throws DecryptionException, MalformedPacketException {
        byte[] fresh = new byte[BLOCK_SIZE];
        random.nextBytes(fresh);
        return processDerand(relayKemSeed, returnPath, data, params, fresh);
    }

    /** {@link #process} with a given replacement block, for test vectors only. */
    public static Processed processDerand(byte[] relayKemSeed, byte[] returnPath, byte[] data,
            ProtocolParams params, byte[] freshBlock) throws DecryptionException, MalformedPacketException {
        if (returnPath.length != size(params)) {
            throw new MalformedPacketException("RET must be " + size(params) + " bytes");
        }
        if (freshBlock.length != BLOCK_SIZE) {
            throw new IllegalArgumentException("replacement block must be 1,584 bytes");
        }
        byte[] plain = Seal.open(relayKemSeed, Labels.RET, AAD.clone(), Bytes.slice(returnPath, 0, BLOCK_SIZE));
        ReturnHop hop;
        try {
            hop = ReturnHop.decode(plain);
        } finally {
            Bytes.zeroize(plain);
        }
        byte[] k = hop.key();
        byte[] wrapped;
        try {
            wrapped = SymSeal.seal(k, Labels.RET_LAYER, NO_AAD, data);
        } finally {
            Bytes.zeroize(k);
        }
        byte[] shifted = Bytes.concat(Bytes.slice(returnPath, BLOCK_SIZE, returnPath.length - BLOCK_SIZE),
                freshBlock);
        return new Processed(hop, shifted, wrapped);
    }

    /**
     * The owner's unwrapping: {@code SymOpen} with each {@code K_i}, from the last
     * hop back to the first.
     *
     * @param keys {@code K_1 … K_n} in path order
     */
    public static byte[] unwrap(List<byte[]> keys, byte[] data) throws DecryptionException {
        byte[] d = data;
        for (int i = keys.size() - 1; i >= 0; i--) {
            d = SymSeal.open(keys.get(i), Labels.RET_LAYER, NO_AAD, d);
        }
        return d;
    }
}
