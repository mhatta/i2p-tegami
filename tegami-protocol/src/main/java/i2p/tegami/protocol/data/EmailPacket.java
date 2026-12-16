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

import java.security.SecureRandom;

import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.DecryptionException;
import i2p.tegami.crypto.Hashes;
import i2p.tegami.crypto.Labels;
import i2p.tegami.crypto.Seal;
import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.InvalidPacketException;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.Protocol;
import i2p.tegami.protocol.ProtocolParams;

/**
 * Email packet {@code E} (spec 7.1): one sealed fragment, stored at {@code KEY}.
 *
 * <pre>
 * TYPE 'E' ‖ VER ‖ KEY[32] ‖ TIME u64 ‖ DV[32] ‖ KEMID[8] ‖ SLEN u32 ‖ SEALED
 *
 * KEY    = H("tegami/email-key/v1", DV ‖ KEMID ‖ SEALED)
 * DV     = H("tegami/dv/v1", DA)
 * SEALED = Seal(KEMPK, "tegami/mail/v1", "E" ‖ 0x01 ‖ DV ‖ KEMID, U)
 * </pre>
 *
 * Every Email packet is exactly {@code EMAIL_SIZE} bytes; the fragment inside is
 * padded to {@link ProtocolParams#fragmentSize()}.
 */
public final class EmailPacket implements DataPacket {
    private final Bytes32 key;
    private final long time;
    private final Bytes32 dv;
    private final byte[] kemId;
    private final byte[] sealed;

    private EmailPacket(Bytes32 key, long time, Bytes32 dv, byte[] kemId, byte[] sealed) {
        this.key = key;
        this.time = time;
        this.dv = dv;
        this.kemId = kemId;
        this.sealed = sealed;
    }

    /** Seals {@code fragment} to the recipient's bundle key. {@code TIME} is 0, as senders send it. */
    public static EmailPacket seal(Fragment fragment, byte[] kemPublicKey, ProtocolParams params,
            SecureRandom random) {
        return build(fragment, kemPublicKey, params, random, null);
    }

    /** {@link #seal} with a fixed X-Wing {@code eseed}, for test vectors only. */
    public static EmailPacket sealDerand(Fragment fragment, byte[] kemPublicKey, ProtocolParams params,
            byte[] eseed) {
        return build(fragment, kemPublicKey, params, null, eseed);
    }

    private static EmailPacket build(Fragment fragment, byte[] kemPublicKey, ProtocolParams params,
            SecureRandom random, byte[] eseed) {
        Bytes32 dv = dvOf(fragment.da());
        byte[] kemId = KeyBundle.kemIdOf(kemPublicKey);
        byte[] aad = aad(dv, kemId);
        byte[] u = fragment.encode(params.fragmentSize());
        byte[] sealed = eseed == null
                ? Seal.seal(kemPublicKey, Labels.MAIL, aad, u, random)
                : Seal.sealDerand(kemPublicKey, Labels.MAIL, aad, u, eseed);
        return new EmailPacket(keyOf(dv, kemId, sealed), 0, dv, kemId, sealed);
    }

    /** {@code DV = H("tegami/dv/v1", DA)}. */
    public static Bytes32 dvOf(Bytes32 da) {
        return Bytes32.of(Hashes.h(Labels.DV, da.bytes()));
    }

    /** {@code KEY = H("tegami/email-key/v1", DV ‖ KEMID ‖ SEALED)}. */
    public static Bytes32 keyOf(Bytes32 dv, byte[] kemId, byte[] sealed) {
        return Bytes32.of(Hashes.h(Labels.EMAIL_KEY, dv.bytes(), kemId, sealed));
    }

    /** {@code aad = "E" ‖ 0x01 ‖ DV ‖ KEMID}. */
    static byte[] aad(Bytes32 dv, byte[] kemId) {
        return Bytes.concat(new byte[] {TYPE_EMAIL, Protocol.VERSION}, dv.bytes(), kemId);
    }

    /**
     * Parses an Email packet. Checks the layout and that the length is exactly
     * {@code EMAIL_SIZE}; {@link #verifyKey()} is the storage node's second check.
     */
    public static EmailPacket decode(byte[] data, ProtocolParams params) throws MalformedPacketException {
        if (data.length != params.emailSize()) {
            throw new MalformedPacketException("Email packet must be " + params.emailSize() + " bytes, got "
                    + data.length);
        }
        ByteReader r = new ByteReader(data);
        r.expect(TYPE_EMAIL, "Email TYPE");
        r.expect(Protocol.VERSION, "Email VER");
        Bytes32 key = r.bytes32("KEY");
        long time = r.u64("TIME");
        Bytes32 dv = r.bytes32("DV");
        byte[] kemId = r.bytes(KeyBundle.KEMID_SIZE, "KEMID");
        int slen = r.length32("SLEN", Integer.MAX_VALUE);
        if (slen != r.remaining()) {
            throw new MalformedPacketException("SLEN does not match the packet length");
        }
        byte[] sealed = r.bytes(slen, "SEALED");
        return new EmailPacket(key, time, dv, kemId, sealed);
    }

    @Override
    public byte type() {
        return TYPE_EMAIL;
    }

    @Override
    public byte[] encode() {
        return new ByteWriter(ProtocolParams.EMAIL_HEADER_SIZE + sealed.length).u8(TYPE_EMAIL).u8(Protocol.VERSION)
                .bytes32(key).u64(time).bytes32(dv).bytes(kemId).var32(sealed).toByteArray();
    }

    /** Storage node check (spec 7.1, MUST): {@code KEY} recomputed from the contents. Status 3 on failure. */
    public void verifyKey() throws InvalidPacketException {
        if (!key.constantTimeEquals(keyOf(dv, kemId, sealed))) {
            throw new InvalidPacketException("KEY does not match the packet contents");
        }
    }

    /** The same packet with {@code TIME} set, as a storage node records it. */
    public EmailPacket withTime(long timeMillis) {
        return new EmailPacket(key, timeMillis, dv, kemId, sealed);
    }

    /**
     * Opens the packet with the decapsulation key that {@code KEMID} names
     * (spec 9.4) and checks {@code DV = H("tegami/dv/v1", DA)}.
     *
     * @throws DecryptionException     if it was not sealed to this key (perhaps not for us)
     * @throws MalformedPacketException if the decrypted fragment does not parse
     * @throws InvalidPacketException  if {@code DV} does not match the fragment's {@code DA}
     */
    public Fragment open(byte[] kemSeed, ProtocolParams params)
            throws DecryptionException, MalformedPacketException, InvalidPacketException {
        byte[] u = Seal.open(kemSeed, Labels.MAIL, aad(dv, kemId), sealed);
        Fragment f = Fragment.decode(u, params);
        if (!dvOf(f.da()).constantTimeEquals(dv)) {
            throw new InvalidPacketException("DV does not match DA");
        }
        return f;
    }

    /** {@code KEY}. */
    public Bytes32 key() {
        return key;
    }

    /** {@code TIME}: 0 from senders, the arrival time at storage nodes. */
    public long time() {
        return time;
    }

    /** {@code DV}. */
    public Bytes32 dv() {
        return dv;
    }

    /** {@code KEMID}. */
    public byte[] kemId() {
        return kemId.clone();
    }

    /** {@code SEALED}. */
    public byte[] sealed() {
        return sealed.clone();
    }
}
