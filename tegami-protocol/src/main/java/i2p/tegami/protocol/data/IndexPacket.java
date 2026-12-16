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

import java.util.List;

import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.InvalidPacketException;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.ProofOfWork;
import i2p.tegami.protocol.Protocol;

/**
 * Index packet {@code I} (spec 7.3): the arrivals in one mailbox for one epoch.
 *
 * <pre>
 * TYPE 'I' ‖ VER ‖ MBX[32] ‖ NP u16 ‖ NP × (KEY[32] ‖ DV[32] ‖ TIME u64 ‖ POW[10])
 * </pre>
 *
 * @param mailbox {@code MBX}
 * @param entries the entries, oldest first in responses
 */
public record IndexPacket(Bytes32 mailbox, List<Entry> entries) implements DataPacket {
    public static final int HEADER_SIZE = 1 + 1 + 32 + 2;
    public static final int ENTRY_SIZE = 32 + 32 + 8 + ProofOfWork.SIZE; // 82

    /**
     * One arrival.
     *
     * @param key  the Email packet's {@code KEY}
     * @param dv   its {@code DV}
     * @param time arrival time; 0 from senders
     * @param pow  proof of work, {@link ProofOfWork#NONE} if none
     */
    public record Entry(Bytes32 key, Bytes32 dv, long time, ProofOfWork pow) {
        public Entry {
            if (time < 0) {
                throw new IllegalArgumentException("TIME must not be negative");
            }
        }

        /** The storage node check of the proof (spec 8.4): valid and at least {@code floor}. */
        public void verifyPow(Bytes32 mailbox, int floor) throws InvalidPacketException {
            if (!pow.verify(mailbox, key)) {
                throw new InvalidPacketException("invalid proof of work");
            }
            if (pow.difficulty() < floor) {
                throw new InvalidPacketException("proof of work below " + floor);
            }
        }
    }

    public IndexPacket {
        entries = List.copyOf(entries);
        if (entries.size() > 0xFFFF) {
            throw new IllegalArgumentException("too many entries");
        }
    }

    /** What a sender stores: {@code NP = 1}, {@code TIME = 0}. */
    public static IndexPacket forStore(Bytes32 mailbox, Bytes32 key, Bytes32 dv, ProofOfWork pow) {
        return new IndexPacket(mailbox, List.of(new Entry(key, dv, 0, pow)));
    }

    public static IndexPacket decode(byte[] data) throws MalformedPacketException {
        ByteReader r = new ByteReader(data);
        r.expect(TYPE_INDEX, "Index TYPE");
        r.expect(Protocol.VERSION, "Index VER");
        Bytes32 mbx = r.bytes32("MBX");
        int np = r.u16("NP");
        if ((long) np * ENTRY_SIZE != r.remaining()) {
            throw new MalformedPacketException("NP " + np + " does not match the packet length");
        }
        Entry[] entries = new Entry[np];
        for (int i = 0; i < np; i++) {
            entries[i] = new Entry(r.bytes32("KEY"), r.bytes32("DV"), r.u64("TIME"), ProofOfWork.read(r));
        }
        return new IndexPacket(mbx, List.of(entries));
    }

    @Override
    public byte type() {
        return TYPE_INDEX;
    }

    @Override
    public byte[] encode() {
        ByteWriter w = new ByteWriter(HEADER_SIZE + entries.size() * ENTRY_SIZE).u8(TYPE_INDEX).u8(Protocol.VERSION)
                .bytes32(mailbox).u16(entries.size());
        for (Entry e : entries) {
            w.bytes32(e.key()).bytes32(e.dv()).u64(e.time()).bytes(e.pow().encode());
        }
        return w.toByteArray();
    }
}
