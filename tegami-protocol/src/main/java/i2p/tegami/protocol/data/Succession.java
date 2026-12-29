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
import java.util.ArrayList;
import java.util.List;

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.crypto.Hashes;
import i2p.tegami.crypto.Labels;
import i2p.tegami.crypto.ReserveKey;
import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.InvalidPacketException;
import i2p.tegami.protocol.MalformedPacketException;

/**
 * The certificate that an identity has replaced its signing key (spec 3.4):
 * signed by its reserve key, so that the address stays.
 *
 * <pre>
 * VER u8 | KH[32] | RALG u8 | RPK[48] | SINCE u64 | SUITE u8 | SIGPK[1984] | RSIG[16224]
 * </pre>
 *
 * {@code KH} is the hash of the key that the address was made with. Each
 * certificate stands for itself, however often the key was replaced; the one
 * with the largest {@code SINCE} counts. It does not fit one datagram through
 * relays, and travels as {@link #PARTS} {@link SuccessionPart}s.
 */
public final class Succession {
    public static final int VERSION = 0x01;
    public static final int SIGNED_SIZE = 1 + 32 + 1 + ReserveKey.PUBLIC_KEY_SIZE + 8 + 1
            + CompositeSignature.PUBLIC_KEY_SIZE;
    public static final int SIZE = SIGNED_SIZE + ReserveKey.SIGNATURE_SIZE; // 18,299
    public static final int PARTS = 3;
    static final int PART_SIZE = (SIZE + PARTS - 1) / PARTS;
    private static final int SUITE = 0x01;

    private final byte[] keyHash;
    private final byte[] reservePublicKey;
    private final long since;
    private final CompositeSignature.PublicKey signingKey;
    private final byte[] signature;
    private final List<Bytes32> partHashes;
    private final Bytes32 hash;

    private Succession(byte[] keyHash, byte[] reservePublicKey, long since, CompositeSignature.PublicKey signingKey,
            byte[] signature) {
        this.keyHash = keyHash;
        this.reservePublicKey = reservePublicKey;
        this.since = since;
        this.signingKey = signingKey;
        this.signature = signature;
        byte[] all = encode();
        List<Bytes32> hs = new ArrayList<>();
        for (int i = 0; i < PARTS; i++) {
            hs.add(partHash(i, partOf(all, i)));
        }
        this.partHashes = List.copyOf(hs);
        this.hash = hashOf(hs);
    }

    /**
     * Makes a certificate; takes about a second on a PC.
     *
     * @param keyHash {@code KH} of the key the address was made with, not of the last one
     * @param random  for the hedged signature, or {@code null} for the deterministic one (test vectors only)
     */
    public static Succession create(byte[] keyHash, ReserveKey reserve, CompositeSignature.PublicKey newKey, long since,
            SecureRandom random) {
        if (keyHash.length != Address.HASH_SIZE || since < 0) {
            throw new IllegalArgumentException("KH must be 32 bytes, and SINCE not negative");
        }
        byte[] sig = reserve.sign(signedMessage(keyHash, reserve.publicKey(), since, newKey), random);
        return new Succession(keyHash.clone(), reserve.publicKey(), since, newKey, sig);
    }

    private static byte[] signedPart(byte[] keyHash, byte[] rpk, long since, CompositeSignature.PublicKey key) {
        return new ByteWriter(SIGNED_SIZE).u8(VERSION).bytes(keyHash).u8(ReserveKey.ALGORITHM).bytes(rpk).u64(since)
                .u8(SUITE).bytes(key.encoded()).toByteArray();
    }

    private static byte[] signedMessage(byte[] keyHash, byte[] rpk, long since, CompositeSignature.PublicKey key) {
        return Bytes.concat(Bytes.ascii(Labels.SUCCESSION), signedPart(keyHash, rpk, since, key));
    }

    /** Parses the {@value #SIZE}-byte form. Checks the layout only; call {@link #verifyFor} before use. */
    public static Succession decode(byte[] data) throws MalformedPacketException {
        if (data.length != SIZE) {
            throw new MalformedPacketException("a certificate must be " + SIZE + " bytes, got " + data.length);
        }
        ByteReader r = new ByteReader(data);
        r.expect(VERSION, "certificate VER");
        byte[] kh = r.bytes(Address.HASH_SIZE, "KH");
        r.expect(ReserveKey.ALGORITHM, "RALG");
        byte[] rpk = r.bytes(ReserveKey.PUBLIC_KEY_SIZE, "RPK");
        long since = r.u64("SINCE");
        r.expect(SUITE, "SUITE");
        CompositeSignature.PublicKey key = CompositeSignature.PublicKey
                .decode(r.bytes(CompositeSignature.PUBLIC_KEY_SIZE, "SIGPK"));
        byte[] sig = r.bytes(ReserveKey.SIGNATURE_SIZE, "RSIG");
        r.expectEnd("certificate");
        return new Succession(kh, rpk, since, key, sig);
    }

    public byte[] encode() {
        return Bytes.concat(signedPart(keyHash, reservePublicKey, since, signingKey), signature);
    }

    /** Whose it says it is. */
    public Address address() {
        return Address.of(keyHash, reserveHash());
    }

    /** Whether it is of the address with this {@code AH}, and signed by its reserve key. */
    public void verifyFor(Bytes32 ah) throws InvalidPacketException {
        if (!ah.equals(Bytes32.of(address().hash()))) {
            throw new InvalidPacketException("the certificate is of another address");
        }
        if (!ReserveKey.verify(reservePublicKey, signedMessage(keyHash, reservePublicKey, since, signingKey),
                signature)) {
            throw new InvalidPacketException("bad signature of the reserve key");
        }
    }

    private static byte[] partOf(byte[] all, int part) {
        int from = part * PART_SIZE;
        return Bytes.slice(all, from, Math.min(PART_SIZE, all.length - from));
    }

    static Bytes32 partHash(int part, byte[] data) {
        return Bytes32.of(Hashes.h(Labels.CERT_PART, Bytes.u8(part), data));
    }

    static Bytes32 hashOf(List<Bytes32> partHashes) {
        byte[][] hs = partHashes.stream().map(Bytes32::bytes).toArray(byte[][]::new);
        return Bytes32.of(Hashes.h(Labels.CERT, hs));
    }

    /** Its parts, without proof of work. */
    public List<SuccessionPart> parts() {
        byte[] all = encode();
        Bytes32 bkey = KeyBundle.bkey(address().hash());
        List<SuccessionPart> out = new ArrayList<>();
        for (int i = 0; i < PARTS; i++) {
            out.add(new SuccessionPart(bkey, since, i, partHashes, i2p.tegami.protocol.ProofOfWork.NONE, partOf(all, i)));
        }
        return out;
    }

    /**
     * Puts the parts of one certificate together.
     *
     * @param parts all of them, in order; each was checked against {@code HC} by {@link SuccessionPart#decode}
     */
    public static Succession join(List<SuccessionPart> parts) throws MalformedPacketException {
        if (parts.size() != PARTS) {
            throw new MalformedPacketException("a certificate has " + PARTS + " parts");
        }
        byte[] all = new byte[0];
        for (int i = 0; i < PARTS; i++) {
            SuccessionPart p = parts.get(i);
            if (p.part() != i || !p.hash().equals(parts.get(0).hash())) {
                throw new MalformedPacketException("parts of different certificates");
            }
            all = Bytes.concat(all, p.data());
        }
        Succession s = decode(all);
        if (s.since != parts.get(0).since()) {
            throw new MalformedPacketException("SINCE of the parts is not that of the certificate");
        }
        return s;
    }

    /** {@code HC}, which stands for this certificate in key bundles and mail. */
    public Bytes32 hash() {
        return hash;
    }

    /** {@code KH}: the hash of the signing key that the address was made with. */
    public byte[] keyHash() {
        return keyHash.clone();
    }

    /** {@code RH}. */
    public byte[] reserveHash() {
        return ReserveKey.hash(reservePublicKey);
    }

    /** When the key was replaced, by its owner's clock. */
    public long since() {
        return since;
    }

    /** The new signing key. */
    public CompositeSignature.PublicKey signingKey() {
        return signingKey;
    }
}
