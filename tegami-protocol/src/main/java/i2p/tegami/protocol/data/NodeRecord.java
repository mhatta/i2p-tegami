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
import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.crypto.Hashes;
import i2p.tegami.crypto.Labels;
import i2p.tegami.crypto.XWing;
import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.InvalidPacketException;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.Protocol;

/**
 * Node record {@code Z} (spec 6.2): binds a node's I2P destination to its relay keys.
 *
 * <pre>
 * TYPE 'Z' ‖ VER ‖ DLEN u16 ‖ DEST ‖ NKEMPK[1216] ‖ NSIGPK[1952] ‖ PVER u8
 *          ‖ FROM u64 ‖ UNTIL u64 ‖ SIG[3373]
 * </pre>
 *
 * {@code SIG} is a composite signature with context label {@code node} over
 * every field before it. Its Ed25519 half is made with the destination's
 * signing key (I2P stores an EdDSA private key as the 32-byte RFC 8032 seed),
 * its ML-DSA-65 half with the private key of {@code NSIGPK}.
 */
public final class NodeRecord implements DataPacket {
    private final I2PDestination destination;
    private final byte[] relayKemPublicKey;
    private final byte[] relaySigningKey;
    private final int protocolVersion;
    private final long from;
    private final long until;
    private final byte[] signature;

    private NodeRecord(I2PDestination destination, byte[] relayKemPublicKey, byte[] relaySigningKey,
            int protocolVersion, long from, long until, byte[] signature) {
        this.destination = destination;
        this.relayKemPublicKey = relayKemPublicKey;
        this.relaySigningKey = relaySigningKey;
        this.protocolVersion = protocolVersion;
        this.from = from;
        this.until = until;
        this.signature = signature;
    }

    /**
     * Creates and signs a node record.
     *
     * @param nodeKey composite key made from the destination's Ed25519 seed and the
     *                node's ML-DSA-65 seed; its Ed25519 half must match the destination
     */
    public static NodeRecord create(I2PDestination destination, CompositeSignature.PrivateKey nodeKey,
            byte[] relayKemPublicKey, int protocolVersion, long from, long until, SecureRandom random) {
        return build(destination, nodeKey, relayKemPublicKey, protocolVersion, from, until, random);
    }

    /** {@link #create} with deterministic ML-DSA, for test vectors only. */
    public static NodeRecord createDeterministic(I2PDestination destination, CompositeSignature.PrivateKey nodeKey,
            byte[] relayKemPublicKey, int protocolVersion, long from, long until) {
        return build(destination, nodeKey, relayKemPublicKey, protocolVersion, from, until, null);
    }

    private static NodeRecord build(I2PDestination destination, CompositeSignature.PrivateKey nodeKey,
            byte[] relayKemPublicKey, int protocolVersion, long from, long until, SecureRandom random) {
        if (!java.util.Arrays.equals(destination.ed25519PublicKey(), nodeKey.publicKey().ed25519())) {
            throw new IllegalArgumentException("Ed25519 key does not belong to the destination");
        }
        if (relayKemPublicKey.length != XWing.PUBLIC_KEY_SIZE) {
            throw new IllegalArgumentException("NKEMPK must be 1216 bytes");
        }
        if (protocolVersion < 1 || protocolVersion > 0xFF || from < 0 || until < 0) {
            throw new IllegalArgumentException("field out of range");
        }
        NodeRecord unsigned = new NodeRecord(destination, relayKemPublicKey.clone(), nodeKey.publicKey().mldsa(),
                protocolVersion, from, until, null);
        byte[] tbs = unsigned.signedPart();
        byte[] sig = random == null
                ? CompositeSignature.signDeterministic(nodeKey, Labels.CTX_NODE, tbs)
                : CompositeSignature.sign(nodeKey, Labels.CTX_NODE, tbs, random);
        return new NodeRecord(destination, unsigned.relayKemPublicKey, unsigned.relaySigningKey, protocolVersion,
                from, until, sig);
    }

    public static NodeRecord decode(byte[] data) throws MalformedPacketException {
        ByteReader r = new ByteReader(data);
        r.expect(TYPE_NODE, "node record TYPE");
        r.expect(Protocol.VERSION, "node record VER");
        int dlen = r.length16("DLEN", I2PDestination.LENGTH);
        I2PDestination dest = I2PDestination.parse(r.bytes(dlen, "DEST"));
        byte[] nkem = r.bytes(XWing.PUBLIC_KEY_SIZE, "NKEMPK");
        byte[] nsig = r.bytes(CompositeSignature.MLDSA_PUBLIC_KEY_SIZE, "NSIGPK");
        int pver = r.u8("PVER");
        long from = r.u64("FROM");
        long until = r.u64("UNTIL");
        byte[] sig = r.bytes(CompositeSignature.SIGNATURE_SIZE, "SIG");
        r.expectEnd("node record");
        if (pver < 1) {
            throw new MalformedPacketException("PVER must be at least 1");
        }
        return new NodeRecord(dest, nkem, nsig, pver, from, until, sig);
    }

    @Override
    public byte type() {
        return TYPE_NODE;
    }

    @Override
    public byte[] encode() {
        return Bytes.concat(signedPart(), signature);
    }

    private byte[] signedPart() {
        return new ByteWriter(4000).u8(TYPE_NODE).u8(Protocol.VERSION).var16(destination.encoded())
                .bytes(relayKemPublicKey).bytes(relaySigningKey).u8(protocolVersion).u64(from).u64(until)
                .toByteArray();
    }

    /**
     * Receiver checks (spec 6.2, MUST): the signature verifies with the
     * destination's Ed25519 key and {@code NSIGPK}, and {@code now} lies in
     * {@code [FROM, UNTIL)}. That {@code NSIGPK} is the node's own rests on the
     * Ed25519 half alone; whoever uses the record compares
     * {@link #relaySigningKeyHash} with what is known of the node.
     */
    public void verify(long nowMillis) throws InvalidPacketException {
        if (from >= until) {
            throw new InvalidPacketException("FROM must be before UNTIL");
        }
        if (nowMillis < from || nowMillis >= until) {
            throw new InvalidPacketException("node record not valid now");
        }
        CompositeSignature.PublicKey pk = CompositeSignature.PublicKey.of(destination.ed25519PublicKey(),
                relaySigningKey);
        if (!CompositeSignature.verify(pk, Labels.CTX_NODE, signedPart(), signature)) {
            throw new InvalidPacketException("bad node record signature");
        }
    }

    /** {@code H("tegami/node/v1", DEST)}. */
    public Bytes32 nodeId() {
        return destination.nodeId();
    }

    public I2PDestination destination() {
        return destination;
    }

    /** {@code NKEMPK}. */
    public byte[] relayKemPublicKey() {
        return relayKemPublicKey.clone();
    }

    /** {@code NSIGPK}. */
    public byte[] relaySigningKey() {
        return relaySigningKey.clone();
    }

    /** {@code NKH = H("tegami/node-key/v1", NSIGPK)}: what a node's ML-DSA key is known by. */
    public Bytes32 relaySigningKeyHash() {
        return keyHash(relaySigningKey);
    }

    /** {@code NKH} of an ML-DSA-65 public key. */
    public static Bytes32 keyHash(byte[] mldsaPublicKey) {
        return Bytes32.of(Hashes.h(Labels.NODE_KEY, mldsaPublicKey));
    }

    /** {@code PVER}: highest protocol version supported. */
    public int protocolVersion() {
        return protocolVersion;
    }

    public long from() {
        return from;
    }

    public long until() {
        return until;
    }
}
