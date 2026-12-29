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

import i2p.tegami.crypto.Address;
import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.crypto.Hashes;
import i2p.tegami.crypto.Labels;
import i2p.tegami.crypto.ReserveKey;
import i2p.tegami.crypto.XWing;
import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.InvalidPacketException;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.ProofOfWork;
import i2p.tegami.protocol.Protocol;

/**
 * Key bundle {@code B} (spec 4.3): an identity's public keys, signed with its
 * long-term composite key and stored at {@code BKEY = H("tegami/bundle/v1", AH)}.
 *
 * <pre>
 * TYPE 'B' ‖ VER 2 ‖ SIGPK_ED[32] ‖ SIGPK_MLDSA[1952] ‖ RH[32] ‖ KEMPK[1216] ‖ KEMID[8]
 *          ‖ FROM u64 ‖ UNTIL u64 ‖ POW u8 ‖ SIG[3373] ‖ WORK[10]        = 6,642 bytes
 * </pre>
 *
 * {@code SIG} covers {@code TYPE} through {@code POW} with context label {@code bundle}.
 * {@code WORK} is a proof of work for storage nodes; it is made for {@code BKEY} and {@code FROM}.
 */
public final class KeyBundle implements DataPacket {
    public static final int SIZE = 6642;
    public static final int VERSION = 0x02;
    /** Of an identity that has replaced its signing key: with {@code KH} and {@code HC} after {@code RH}. */
    public static final int VERSION_REPLACED = 0x03;
    public static final int SIZE_REPLACED = SIZE + 64;
    public static final int KEMID_SIZE = 8;
    private static final int SIGNED_SIZE = SIZE - CompositeSignature.SIGNATURE_SIZE - ProofOfWork.SIZE; // 3,259

    private final CompositeSignature.PublicKey signingKey;
    private final byte[] reserveHash;
    /** {@code KH} and {@code HC} of version 3, else {@code null}. */
    private final byte[] keyHash;
    private final Bytes32 succession;
    private final byte[] kemPublicKey;
    private final byte[] kemId;
    private final long from;
    private final long until;
    private final int pow;
    private final byte[] signature;
    private final ProofOfWork work;

    private KeyBundle(CompositeSignature.PublicKey signingKey, byte[] reserveHash, byte[] keyHash, Bytes32 succession,
            byte[] kemPublicKey, byte[] kemId, long from, long until, int pow, byte[] signature, ProofOfWork work) {
        this.signingKey = signingKey;
        this.reserveHash = reserveHash;
        this.keyHash = keyHash;
        this.succession = succession;
        this.kemPublicKey = kemPublicKey;
        this.kemId = kemId;
        this.from = from;
        this.until = until;
        this.pow = pow;
        this.signature = signature;
        this.work = work;
    }

    /**
     * Creates and signs a bundle (hedged ML-DSA).
     *
     * @param reserveHash {@code RH} of the identity, see {@link ReserveKey#hash()}
     */
    public static KeyBundle create(CompositeSignature.PrivateKey identity, byte[] reserveHash, byte[] kemPublicKey,
            long from, long until, int pow, SecureRandom random) {
        return build(identity, reserveHash, null, kemPublicKey, from, until, pow, random);
    }

    /** As {@link #create}, for an identity whose signing key {@code identity} is the one that {@code s} names. */
    public static KeyBundle create(CompositeSignature.PrivateKey identity, Succession s, byte[] kemPublicKey,
            long from, long until, int pow, SecureRandom random) {
        if (!s.signingKey().equals(identity.publicKey())) {
            throw new IllegalArgumentException("the certificate is for another key");
        }
        return build(identity, s.reserveHash(), s, kemPublicKey, from, until, pow, random);
    }

    /** {@link #create} with deterministic ML-DSA, for test vectors only. */
    public static KeyBundle createDeterministic(CompositeSignature.PrivateKey identity, byte[] reserveHash,
            byte[] kemPublicKey, long from, long until, int pow) {
        return build(identity, reserveHash, null, kemPublicKey, from, until, pow, null);
    }

    /** As above, after the signing key was replaced. */
    public static KeyBundle createDeterministic(CompositeSignature.PrivateKey identity, Succession s,
            byte[] kemPublicKey, long from, long until, int pow) {
        return build(identity, s.reserveHash(), s, kemPublicKey, from, until, pow, null);
    }

    private static KeyBundle build(CompositeSignature.PrivateKey identity, byte[] reserveHash, Succession s, byte[] kemPublicKey,
            long from, long until, int pow, SecureRandom random) {
        if (kemPublicKey.length != XWing.PUBLIC_KEY_SIZE) {
            throw new IllegalArgumentException("KEMPK must be 1216 bytes");
        }
        if (pow < 0 || pow > 0xFF || from < 0 || until < 0) {
            throw new IllegalArgumentException("field out of range");
        }
        if (reserveHash.length != ReserveKey.HASH_SIZE) {
            throw new IllegalArgumentException("RH must be 32 bytes");
        }
        KeyBundle unsigned = new KeyBundle(identity.publicKey(), reserveHash.clone(),
                s == null ? null : s.keyHash(), s == null ? null : s.hash(), kemPublicKey.clone(), kemIdOf(kemPublicKey), from, until, pow, null, ProofOfWork.NONE);
        byte[] tbs = unsigned.signedPart();
        byte[] sig = random == null
                ? CompositeSignature.signDeterministic(identity, Labels.CTX_BUNDLE, tbs)
                : CompositeSignature.sign(identity, Labels.CTX_BUNDLE, tbs, random);
        return new KeyBundle(unsigned.signingKey, unsigned.reserveHash, unsigned.keyHash, unsigned.succession,
                unsigned.kemPublicKey, unsigned.kemId, from, until, pow, sig, ProofOfWork.NONE);
    }

    /** The same bundle with {@code bits} of work done for it; 0 for none. */
    public KeyBundle withWork(int bits) {
        return new KeyBundle(signingKey, reserveHash, keyHash, succession, kemPublicKey, kemId, from, until, pow, signature,
                bits == 0 ? ProofOfWork.NONE : ProofOfWork.computeBundle(bkey(), from, bits));
    }

    /** {@code KEMID = H("tegami/kemid/v1", KEMPK)[0:8]}. */
    public static byte[] kemIdOf(byte[] kemPublicKey) {
        return Bytes.slice(Hashes.h(Labels.KEMID, kemPublicKey), 0, KEMID_SIZE);
    }

    /** {@code BKEY = H("tegami/bundle/v1", AH)}. */
    public static Bytes32 bkey(byte[] ah) {
        return Bytes32.of(Hashes.h(Labels.BUNDLE, ah));
    }

    /** Parses the 6,642-byte form, or that of version 3. Checks the layout only; call {@link #verify} before use. */
    public static KeyBundle decode(byte[] data) throws MalformedPacketException {
        boolean replaced = data.length == SIZE_REPLACED;
        if (data.length != SIZE && !replaced) {
            throw new MalformedPacketException("key bundle must be " + SIZE + " or " + SIZE_REPLACED + " bytes, got "
                    + data.length);
        }
        ByteReader r = new ByteReader(data);
        r.expect(TYPE_BUNDLE, "bundle TYPE");
        r.expect(replaced ? VERSION_REPLACED : VERSION, "bundle VER");
        byte[] ed = r.bytes(CompositeSignature.ED25519_PUBLIC_KEY_SIZE, "SIGPK_ED");
        byte[] ml = r.bytes(CompositeSignature.MLDSA_PUBLIC_KEY_SIZE, "SIGPK_MLDSA");
        byte[] reserve = r.bytes(ReserveKey.HASH_SIZE, "RH");
        byte[] kh = replaced ? r.bytes(Address.HASH_SIZE, "KH") : null;
        Bytes32 hc = replaced ? r.bytes32("HC") : null;
        byte[] kem = r.bytes(XWing.PUBLIC_KEY_SIZE, "KEMPK");
        byte[] kemId = r.bytes(KEMID_SIZE, "KEMID");
        long from = r.u64("FROM");
        long until = r.u64("UNTIL");
        int pow = r.u8("POW");
        byte[] sig = r.bytes(CompositeSignature.SIGNATURE_SIZE, "SIG");
        ProofOfWork work = ProofOfWork.read(r);
        r.expectEnd("bundle");
        return new KeyBundle(CompositeSignature.PublicKey.of(ed, ml), reserve, kh, hc, kem, kemId, from, until, pow, sig,
                work);
    }

    @Override
    public byte type() {
        return TYPE_BUNDLE;
    }

    @Override
    public byte[] encode() {
        return Bytes.concat(signedPart(), signature, work.encode());
    }

    private byte[] signedPart() {
        ByteWriter w = new ByteWriter(SIGNED_SIZE + SIZE_REPLACED - SIZE).u8(TYPE_BUNDLE)
                .u8(isReplaced() ? VERSION_REPLACED : VERSION)
                .bytes(signingKey.ed25519()).bytes(signingKey.mldsa()).bytes(reserveHash);
        if (isReplaced()) {
            w.bytes(keyHash).bytes32(succession);
        }
        byte[] out = w.bytes(kemPublicKey).bytes(kemId).u64(from).u64(until).u8(pow).toByteArray();
        assert out.length == SIGNED_SIZE + (isReplaced() ? SIZE_REPLACED - SIZE : 0);
        return out;
    }

    /**
     * Receiver checks 2–4 of spec 4.3 (MUST): {@code KEMID} matches {@code KEMPK},
     * the signature is valid, and {@code FROM < UNTIL ≤ FROM + 90 days}.
     * Check 1 (the address) is {@link #verifyFor(Address)}.
     */
    public void verify() throws InvalidPacketException {
        if (!Bytes.constantTimeEquals(kemId, kemIdOf(kemPublicKey))) {
            throw new InvalidPacketException("KEMID does not match KEMPK");
        }
        if (from >= until) {
            throw new InvalidPacketException("FROM must be before UNTIL");
        }
        if (until - from > Protocol.BUNDLE_MAX_VALIDITY.toMillis()) {
            throw new InvalidPacketException("validity period longer than 90 days");
        }
        if (!CompositeSignature.verify(signingKey, Labels.CTX_BUNDLE, signedPart(), signature)) {
            throw new InvalidPacketException("bad bundle signature");
        }
    }

    /**
     * Whether it is of an identity that says it has replaced its signing key.
     * Then the other checks do not show that it is the owner's: it also takes
     * the certificate with {@link #succession}, see {@link #verifyWith}.
     */
    public boolean isReplaced() {
        return succession != null;
    }

    /** {@code HC} of the certificate for its signing key, or {@code null} if the key is the first one. */
    public Bytes32 succession() {
        return succession;
    }

    /** Whether its signing key is the one that {@code s}, already verified, names for this address. */
    public void verifyWith(Succession s) throws InvalidPacketException {
        if (!isReplaced() || !s.hash().equals(succession) || !s.signingKey().equals(signingKey)
                || !s.address().equals(address())) {
            throw new InvalidPacketException("the certificate is not that of the bundle");
        }
    }

    /**
     * All four receiver checks of spec 4.3 for a bundle about to be used with
     * {@code address}; if it {@link #isReplaced}, that is not enough.
     */
    public void verifyFor(Address address) throws InvalidPacketException {
        if (!address.equals(address())) {
            throw new InvalidPacketException("bundle does not belong to " + address);
        }
        verify();
    }

    /** Check 5 of spec 4.3: whether the encryption key may be used at {@code now}. */
    public boolean isUsableAt(long nowMillis) {
        return from <= nowMillis && nowMillis < until;
    }

    /**
     * Storage node checks (spec 4.3, MUST): checks 2–4, {@code BKEY} equal to
     * {@code H("tegami/bundle/v1", AH)}, and {@code FROM} no more than one day ahead.
     * If it {@link #isReplaced}, that is not enough.
     */
    public void verifyForStorage(Bytes32 storeKey, long nowMillis) throws InvalidPacketException {
        if (!storeKey.equals(bkey())) {
            throw new InvalidPacketException("BKEY does not match the bundle's address");
        }
        if (from > nowMillis + Protocol.BUNDLE_MAX_FUTURE.toMillis()) {
            throw new InvalidPacketException("FROM is more than a day in the future");
        }
        verify();
    }

    /** Whether this bundle should replace {@code other} at the same {@code BKEY}: the larger {@code FROM} wins. */
    public boolean supersedes(KeyBundle other) {
        return from > other.from;
    }

    /** The address of the identity that signed this bundle. */
    public Address address() {
        return isReplaced() ? Address.of(keyHash, reserveHash) : Address.of(signingKey, reserveHash);
    }

    /** The DHT key this bundle is stored at. */
    public Bytes32 bkey() {
        return bkey(address().hash());
    }

    public CompositeSignature.PublicKey signingKey() {
        return signingKey;
    }

    /** {@code RH}: the hash of the reserve key. */
    public byte[] reserveHash() {
        return reserveHash.clone();
    }

    public byte[] kemPublicKey() {
        return kemPublicKey.clone();
    }

    public byte[] kemId() {
        return kemId.clone();
    }

    public long from() {
        return from;
    }

    public long until() {
        return until;
    }

    /** Proof-of-work difficulty required for the public mailbox. */
    public int pow() {
        return pow;
    }

    /** {@code WORK}: what storage nodes ask for; nobody else needs to check it. */
    public ProofOfWork work() {
        return work;
    }

    public byte[] signature() {
        return signature.clone();
    }
}
