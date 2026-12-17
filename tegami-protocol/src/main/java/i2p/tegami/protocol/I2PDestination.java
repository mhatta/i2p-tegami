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

import java.util.Arrays;

import i2p.tegami.crypto.Base32;
import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.Hashes;
import i2p.tegami.crypto.Labels;

/**
 * An I2P Destination as it appears on the wire, restricted to what Tegami
 * accepts: the signing type MUST be EdDSA (Ed25519) (spec 6.1).
 *
 * <pre>
 * public key       bytes[256]   (unused by Tegami)
 * signing key      bytes[128]   Ed25519 key right-justified, preceded by padding
 * certificate      type u8 = 5 (KEY), length u16 = 4,
 *                  signing type u16 = 7 (EdDSA_SHA512_Ed25519), crypto type u16
 * </pre>
 *
 * That makes exactly 391 bytes. This class does not depend on the I2P library
 * so that the packet code stays pure Java; it only reads the fields it needs.
 */
public final class I2PDestination {
    public static final int PUBLIC_KEY_FIELD = 256;
    public static final int SIGNING_KEY_FIELD = 128;
    public static final int CERT_TYPE_KEY = 5;
    public static final int SIG_TYPE_EDDSA_SHA512_ED25519 = 7;
    public static final int LENGTH = PUBLIC_KEY_FIELD + SIGNING_KEY_FIELD + 1 + 2 + 4; // 391
    public static final int ED25519_KEY_SIZE = 32;

    private final byte[] encoded;
    private final byte[] signingKey;
    // computed on first use; the DHT compares node IDs constantly (spec 6.2)
    private volatile Bytes32 nodeId;
    private int hash;

    private I2PDestination(byte[] encoded, byte[] signingKey) {
        this.encoded = encoded;
        this.signingKey = signingKey;
    }

    /**
     * Parses a destination.
     *
     * @throws MalformedPacketException if it is not a 391-byte destination with an
     *         Ed25519 signing key and a key certificate
     */
    public static I2PDestination parse(byte[] data) throws MalformedPacketException {
        if (data.length != LENGTH) {
            throw new MalformedPacketException("destination must be " + LENGTH + " bytes (EdDSA), got " + data.length);
        }
        ByteReader r = new ByteReader(data);
        r.skip(PUBLIC_KEY_FIELD, "destination public key");
        r.skip(SIGNING_KEY_FIELD - ED25519_KEY_SIZE, "destination padding");
        byte[] spk = r.bytes(ED25519_KEY_SIZE, "destination signing key");
        r.expect(CERT_TYPE_KEY, "destination certificate type");
        if (r.u16("certificate length") != 4) {
            throw new MalformedPacketException("destination certificate length must be 4");
        }
        int sigType = r.u16("signing type");
        if (sigType != SIG_TYPE_EDDSA_SHA512_ED25519) {
            throw new MalformedPacketException("destination signing type must be EdDSA (7), got " + sigType);
        }
        r.u16("crypto type");
        r.expectEnd("destination");
        return new I2PDestination(data.clone(), spk);
    }

    /**
     * Builds a destination for an Ed25519 key, for tests and test vectors.
     * The public key field and padding are filled with {@code filler}, which a
     * real router fills with random data.
     */
    public static I2PDestination build(byte[] ed25519PublicKey, int cryptoType, byte filler) {
        if (ed25519PublicKey.length != ED25519_KEY_SIZE) {
            throw new IllegalArgumentException("Ed25519 key must be 32 bytes");
        }
        byte[] pad = new byte[PUBLIC_KEY_FIELD + SIGNING_KEY_FIELD - ED25519_KEY_SIZE];
        Arrays.fill(pad, filler);
        byte[] enc = new ByteWriter(LENGTH).bytes(pad).bytes(ed25519PublicKey)
                .u8(CERT_TYPE_KEY).u16(4).u16(SIG_TYPE_EDDSA_SHA512_ED25519).u16(cryptoType).toByteArray();
        return new I2PDestination(enc, ed25519PublicKey.clone());
    }

    /** The destination bytes. */
    public byte[] encoded() {
        return encoded.clone();
    }

    /** The Ed25519 signing public key. */
    public byte[] ed25519PublicKey() {
        return signingKey.clone();
    }

    /** Node ID: {@code H("tegami/node/v1", DEST)} (spec 6.2). */
    public Bytes32 nodeId() {
        Bytes32 id = nodeId;
        if (id == null) {
            id = Bytes32.of(Hashes.h(Labels.NODE, encoded));
            nodeId = id;
        }
        return id;
    }

    /** The {@code .b32.i2p} host name: Base32 of SHA-256 of the destination. */
    public String b32() {
        return Base32.encode(Hashes.sha256(encoded)) + ".b32.i2p";
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof I2PDestination d && Arrays.equals(encoded, d.encoded);
    }

    @Override
    public int hashCode() {
        int h = hash;
        if (h == 0) {
            h = Arrays.hashCode(encoded);
            hash = h;
        }
        return h;
    }

    @Override
    public String toString() {
        return b32();
    }

    /** Hex of the destination, for logs and test output. */
    public String toHex() {
        return Bytes.toHex(encoded);
    }
}
