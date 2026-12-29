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

package i2p.tegami.protocol.data;

import java.util.ArrayList;
import java.util.List;

import i2p.tegami.crypto.Bytes;
import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.ProofOfWork;

/**
 * {@code C}: a part of a {@link Succession} (spec 5.7), stored where the key
 * bundles of the address are.
 *
 * <pre>
 * 'C' | 0x01 | BKEY[32] | SINCE u64 | PART u8 | H0[32] | H1[32] | H2[32] | WORK[10] | DATA
 * </pre>
 *
 * The hashes of all parts are in each, so that each can be checked against
 * {@code HC} by itself, and parts of different certificates are not mixed up.
 * {@code WORK} is that of a key bundle with {@code SINCE} for {@code FROM}.
 */
public final class SuccessionPart implements DataPacket {
    static final int HEADER_SIZE = 1 + 1 + 32 + 8 + 1 + 32 * Succession.PARTS + ProofOfWork.SIZE;

    private final Bytes32 bkey;
    private final long since;
    private final int part;
    private final List<Bytes32> hashes;
    private final ProofOfWork work;
    private final byte[] data;
    private final Bytes32 hash;

    SuccessionPart(Bytes32 bkey, long since, int part, List<Bytes32> hashes, ProofOfWork work, byte[] data) {
        this.bkey = bkey;
        this.since = since;
        this.part = part;
        this.hashes = hashes;
        this.work = work;
        this.data = data;
        this.hash = Succession.hashOf(hashes);
    }

    /** The same part with this proof, which all parts of a certificate share. */
    public SuccessionPart withWork(ProofOfWork work) {
        return new SuccessionPart(bkey, since, part, hashes, work, data);
    }

    /** Parses a part, and checks that its DATA is what its hash says. */
    public static SuccessionPart decode(byte[] b) throws MalformedPacketException {
        if (b.length <= HEADER_SIZE || b.length > HEADER_SIZE + Succession.PART_SIZE) {
            throw new MalformedPacketException("bad size of a part of a certificate: " + b.length);
        }
        ByteReader r = new ByteReader(b);
        r.expect(TYPE_SUCCESSION, "certificate TYPE");
        r.expect(Succession.VERSION, "certificate VER");
        Bytes32 bkey = r.bytes32("BKEY");
        long since = r.u64("SINCE");
        int part = r.u8("PART");
        if (part >= Succession.PARTS) {
            throw new MalformedPacketException("PART " + part);
        }
        List<Bytes32> hs = new ArrayList<>();
        for (int i = 0; i < Succession.PARTS; i++) {
            hs.add(r.bytes32("H" + i));
        }
        ProofOfWork work = ProofOfWork.read(r);
        byte[] data = r.rest();
        if (!Succession.partHash(part, data).equals(hs.get(part))) {
            throw new MalformedPacketException("DATA is not what its hash says");
        }
        return new SuccessionPart(bkey, since, part, List.copyOf(hs), work, data);
    }

    @Override
    public byte type() {
        return TYPE_SUCCESSION;
    }

    @Override
    public byte[] encode() {
        ByteWriter w = new ByteWriter(HEADER_SIZE + data.length).u8(TYPE_SUCCESSION).u8(Succession.VERSION).bytes32(bkey)
                .u64(since).u8(part);
        for (Bytes32 h : hashes) {
            w.bytes32(h);
        }
        return w.bytes(work.encode()).bytes(data).toByteArray();
    }

    /** Where it says it belongs; only the whole certificate proves it. */
    public Bytes32 bkey() {
        return bkey;
    }

    public long since() {
        return since;
    }

    /** From 0. */
    public int part() {
        return part;
    }

    public ProofOfWork work() {
        return work;
    }

    /** {@code HC} of the certificate. */
    public Bytes32 hash() {
        return hash;
    }

    byte[] data() {
        return Bytes.slice(data, 0, data.length);
    }
}
