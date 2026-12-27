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

import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;

/**
 * Fragment {@code U}: the plaintext inside an Email packet (spec 7.2).
 *
 * <pre>
 * TYPE 'U' ‖ VER 2 ‖ MSID[32] ‖ DA[32] ‖ FRID u16 ‖ NFR u16 ‖ HLEN u16 ‖ HDR
 *          ‖ CALG u8 ‖ MLEN u32 ‖ MSG ‖ PAD (zeros up to the fragment size)
 * </pre>
 *
 * Fragment 0 carries the header; all others have {@code HLEN = 0}. The pad's
 * content is not checked when reading, as the spec says; it is not kept, and
 * {@link #encode(int)} always pads with zeros.
 */
public final class Fragment {
    public static final int VERSION = 0x02;
    public static final int CALG_NONE = 0;
    public static final int CALG_DEFLATE = 1;

    /** Fixed fields: TYPE, VER, MSID, DA, FRID, NFR, HLEN, CALG, MLEN. */
    public static final int FIXED_SIZE = 1 + 1 + 32 + 32 + 2 + 2 + 2 + 1 + 4; // 77

    private final Bytes32 msid;
    private final Bytes32 da;
    private final int frid;
    private final int nfr;
    private final MailHeader header;
    private final int calg;
    private final byte[] message;

    /**
     * @param header  the header for fragment 0, {@code null} for the others
     * @param message the part of {@code MSG_ALL} this fragment carries
     */
    public Fragment(Bytes32 msid, Bytes32 da, int frid, int nfr, MailHeader header, int calg, byte[] message) {
        if (nfr < 1 || nfr > 0xFFFF || frid < 0 || frid >= nfr) {
            throw new IllegalArgumentException("bad FRID/NFR " + frid + "/" + nfr);
        }
        if ((frid == 0) != (header != null)) {
            throw new IllegalArgumentException("fragment 0, and only fragment 0, carries the header");
        }
        if (calg != CALG_NONE && calg != CALG_DEFLATE) {
            throw new IllegalArgumentException("unknown CALG " + calg);
        }
        this.msid = msid;
        this.da = da;
        this.frid = frid;
        this.nfr = nfr;
        this.header = header;
        this.calg = calg;
        this.message = message.clone();
    }

    /** How many message bytes fit in a fragment of {@code fragmentSize} with the given header (or none). */
    public static int capacity(int fragmentSize, MailHeader header) {
        return fragmentSize - FIXED_SIZE - (header == null ? 0 : header.size());
    }

    /** Encodes and pads with zeros to exactly {@code fragmentSize} bytes. */
    public byte[] encode(int fragmentSize) {
        int used = FIXED_SIZE + (header == null ? 0 : header.size()) + message.length;
        if (used > fragmentSize) {
            throw new IllegalArgumentException("fragment needs " + used + " bytes, only " + fragmentSize + " available");
        }
        ByteWriter w = new ByteWriter(fragmentSize).u8(DataPacket.TYPE_FRAGMENT).u8(VERSION)
                .bytes32(msid).bytes32(da).u16(frid).u16(nfr).u16(header == null ? 0 : header.size());
        if (header != null) {
            header.write(w);
        }
        w.u8(calg).var32(message).zeros(fragmentSize - used);
        return w.toByteArray();
    }

    /**
     * Parses a fragment.
     *
     * @throws MalformedPacketException if the layout is wrong, {@code NFR} is outside
     *         {@code 1..MAX_FRAGMENTS}, {@code FRID ≥ NFR}, the header is missing from
     *         fragment 0 or present in another, or {@code CALG} is unknown
     */
    public static Fragment decode(byte[] data, ProtocolParams params) throws MalformedPacketException {
        ByteReader r = new ByteReader(data);
        r.expect(DataPacket.TYPE_FRAGMENT, "fragment TYPE");
        r.expect(VERSION, "fragment VER");
        Bytes32 msid = r.bytes32("MSID");
        Bytes32 da = r.bytes32("DA");
        int frid = r.u16("FRID");
        int nfr = r.u16("NFR");
        if (nfr < 1 || nfr > params.maxFragments()) {
            throw new MalformedPacketException("NFR " + nfr + " out of range");
        }
        if (frid >= nfr) {
            throw new MalformedPacketException("FRID " + frid + " >= NFR " + nfr);
        }
        int hlen = r.length16("HLEN", MailHeader.MAX_SIZE);
        if ((frid == 0) != (hlen > 0)) {
            throw new MalformedPacketException(frid == 0 ? "fragment 0 has no header" : "header outside fragment 0");
        }
        MailHeader header = hlen > 0 ? MailHeader.read(r, hlen) : null;
        int calg = r.u8("CALG");
        if (calg != CALG_NONE && calg != CALG_DEFLATE) {
            throw new MalformedPacketException("unknown CALG " + calg);
        }
        int mlen = r.length32("MLEN", Integer.MAX_VALUE);
        byte[] msg = r.bytes(mlen, "MSG");
        r.rest(); // PAD: not checked
        return new Fragment(msid, da, frid, nfr, header, calg, msg);
    }

    /** {@code MSID}. */
    public Bytes32 msid() {
        return msid;
    }

    /** {@code DA}: deletion authorisation. Secret until the recipient deletes. */
    public Bytes32 da() {
        return da;
    }

    /** {@code FRID}. */
    public int frid() {
        return frid;
    }

    /** {@code NFR}. */
    public int nfr() {
        return nfr;
    }

    /** {@code HDR}, present only in fragment 0. */
    public MailHeader header() {
        return header;
    }

    /** {@code CALG}. */
    public int calg() {
        return calg;
    }

    /** {@code MSG}. */
    public byte[] message() {
        return message.clone();
    }
}
