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
import i2p.tegami.protocol.ByteReader;
import i2p.tegami.protocol.ByteWriter;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.InvalidPacketException;
import i2p.tegami.protocol.MalformedPacketException;

/**
 * Sender information {@code HDR} carried only in fragment 0 (spec 7.2).
 *
 * <pre>
 * FLAGS u8 (bit0 SIGNED, bit1 PAIR) ‖ RCPT[32] ‖ MSIZE u32 ‖ MHASH[32]
 *   ‖ (PAIRSEC[32] ‖ PAIRFROM u32)       if PAIR
 *   ‖ (SSIGPK[32 + 1952] ‖ SRH[32] ‖ SIG[3373])    if SIGNED
 * </pre>
 *
 * {@code SIG} has context label {@code mail} and covers
 * {@code MSID ‖ u16(NFR) ‖ FLAGS ‖ RCPT ‖ MSIZE ‖ MHASH ‖ (PAIRSEC ‖ PAIRFROM) ‖ SRH}.
 * A PAIR in unsigned mail parses but is ignored (spec 9.1).
 */
public final class MailHeader {
    public static final int FLAG_SIGNED = 0x01;
    public static final int FLAG_PAIR = 0x02;
    /** The signing key is not the one the address was made with: {@code SKH} and {@code SHC} follow {@code SRH}. */
    public static final int FLAG_REPLACED = 0x04;
    /** The certificate for the signing key stands at the beginning of MSG_ALL. */
    public static final int FLAG_CERTIFICATE = 0x08;
    private static final int KNOWN_FLAGS = FLAG_SIGNED | FLAG_PAIR | FLAG_REPLACED | FLAG_CERTIFICATE;

    /** Length without the optional parts: FLAGS, RCPT, MSIZE, MHASH. */
    public static final int BASE_SIZE = 1 + 32 + 4 + 32; // 69
    public static final int PAIR_SIZE = 32 + 4;
    public static final int SIGNED_SIZE = CompositeSignature.PUBLIC_KEY_SIZE + ReserveKey.HASH_SIZE
            + CompositeSignature.SIGNATURE_SIZE;
    public static final int REPLACED_SIZE = 32 + 32;
    public static final int MAX_SIZE = BASE_SIZE + PAIR_SIZE + SIGNED_SIZE + REPLACED_SIZE; // 5,558

    private final int flags;
    private final Bytes32 recipient;
    private final long messageSize;
    private final Bytes32 messageHash;
    private final Bytes32 pairSecret;
    private final long pairFrom;
    private final CompositeSignature.PublicKey senderKey;
    private final byte[] senderReserve;
    /** {@code SKH} and {@code SHC} with REPLACED, else {@code null}. */
    private final byte[] senderKeyHash;
    private final Bytes32 succession;
    private final byte[] signature;

    private MailHeader(int flags, Bytes32 recipient, long messageSize, Bytes32 messageHash, Bytes32 pairSecret,
            long pairFrom, CompositeSignature.PublicKey senderKey, byte[] senderReserve, byte[] senderKeyHash,
            Bytes32 succession, byte[] signature) {
        this.flags = flags;
        this.recipient = recipient;
        this.messageSize = messageSize;
        this.messageHash = messageHash;
        this.pairSecret = pairSecret;
        this.pairFrom = pairFrom;
        this.senderKey = senderKey;
        this.senderReserve = senderReserve;
        this.senderKeyHash = senderKeyHash;
        this.succession = succession;
        this.signature = signature;
    }

    /** {@code MHASH = H("tegami/msg/v1", CALG ‖ MSG_ALL)}. */
    public static Bytes32 messageHash(int calg, byte[] messageAll) {
        return Bytes32.of(Hashes.h(Labels.MSG, Bytes.u8(calg), messageAll));
    }

    /** An anonymous (unsigned) header, without a pair proposal. */
    public static MailHeader anonymous(Bytes32 recipient, long messageSize, Bytes32 messageHash) {
        checkU32(messageSize);
        return new MailHeader(0, recipient, messageSize, messageHash, null, 0, null, null, null, null, null);
    }

    /**
     * A signed header.
     *
     * @param senderReserve {@code RH} of the sender, which the address is computed from with the signing key
     * @param pairSecret {@code P} to offer the recipient, or {@code null} for no pair proposal
     * @param pairFrom   first epoch for {@code P}; ignored without {@code pairSecret}
     * @param random     randomness for hedged ML-DSA, or {@code null} for the deterministic
     *                   variant (test vectors only)
     */
    public static MailHeader signed(CompositeSignature.PrivateKey sender, byte[] senderReserve, Bytes32 msid, int nfr,
            Bytes32 recipient, long messageSize, Bytes32 messageHash, Bytes32 pairSecret, long pairFrom, SecureRandom random) {
        return signed(sender, senderReserve, null, false, msid, nfr, recipient, messageSize, messageHash, pairSecret,
                pairFrom, random);
    }

    /**
     * As above, of an identity that may have replaced its signing key.
     *
     * @param s        the certificate for {@code sender}, or {@code null} if it is the first key
     * @param attached whether the certificate stands at the beginning of MSG_ALL
     */
    public static MailHeader signed(CompositeSignature.PrivateKey sender, byte[] senderReserve, Succession s,
            boolean attached, Bytes32 msid, int nfr, Bytes32 recipient, long messageSize, Bytes32 messageHash,
            Bytes32 pairSecret, long pairFrom, SecureRandom random) {
        checkU32(messageSize);
        int flags = FLAG_SIGNED | (pairSecret != null ? FLAG_PAIR : 0) | (s != null ? FLAG_REPLACED : 0)
                | (attached ? FLAG_CERTIFICATE : 0);
        if (attached && s == null) {
            throw new IllegalArgumentException("no certificate to attach");
        }
        if (pairSecret != null) {
            checkU32(pairFrom);
        } else {
            pairFrom = 0;
        }
        if (senderReserve.length != ReserveKey.HASH_SIZE) {
            throw new IllegalArgumentException("RH must be 32 bytes");
        }
        byte[] reserve = senderReserve.clone();
        byte[] kh = s == null ? null : s.keyHash();
        Bytes32 hc = s == null ? null : s.hash();
        MailHeader unsigned = new MailHeader(flags, recipient, messageSize, messageHash, pairSecret, pairFrom,
                sender.publicKey(), reserve, kh, hc, null);
        byte[] tbs = unsigned.signedData(msid, nfr);
        byte[] sig = random == null
                ? CompositeSignature.signDeterministic(sender, Labels.CTX_MAIL, tbs)
                : CompositeSignature.sign(sender, Labels.CTX_MAIL, tbs, random);
        return new MailHeader(flags, recipient, messageSize, messageHash, pairSecret, pairFrom, sender.publicKey(),
                reserve, kh, hc, sig);
    }

    private static void checkU32(long v) {
        if (v < 0 || v > 0xFFFF_FFFFL) {
            throw new IllegalArgumentException("u32 out of range: " + v);
        }
    }

    /** Reads exactly {@code length} bytes as a header. */
    static MailHeader read(ByteReader r, int length) throws MalformedPacketException {
        int start = r.position();
        int flags = r.u8("FLAGS");
        if ((flags & ~KNOWN_FLAGS) != 0) {
            throw new MalformedPacketException("unknown FLAGS bits 0x" + Integer.toHexString(flags));
        }
        if ((flags & FLAG_REPLACED) != 0 && (flags & FLAG_SIGNED) == 0
                || (flags & FLAG_CERTIFICATE) != 0 && (flags & FLAG_REPLACED) == 0) {
            throw new MalformedPacketException("REPLACED is for signed mail, and CERTIFICATE for REPLACED");
        }
        if (length != sizeFor(flags)) {
            throw new MalformedPacketException("HLEN " + length + " does not match FLAGS");
        }
        Bytes32 rcpt = r.bytes32("RCPT");
        long msize = r.u32("MSIZE");
        Bytes32 mhash = r.bytes32("MHASH");
        Bytes32 pairSecret = null;
        long pairFrom = 0;
        if ((flags & FLAG_PAIR) != 0) {
            pairSecret = r.bytes32("PAIRSEC");
            pairFrom = r.u32("PAIRFROM");
        }
        CompositeSignature.PublicKey senderKey = null;
        byte[] reserve = null;
        byte[] kh = null;
        Bytes32 hc = null;
        byte[] sig = null;
        if ((flags & FLAG_SIGNED) != 0) {
            senderKey = CompositeSignature.PublicKey.decode(r.bytes(CompositeSignature.PUBLIC_KEY_SIZE, "SSIGPK"));
            reserve = r.bytes(ReserveKey.HASH_SIZE, "SRH");
            if ((flags & FLAG_REPLACED) != 0) {
                kh = r.bytes(Address.HASH_SIZE, "SKH");
                hc = r.bytes32("SHC");
            }
            sig = r.bytes(CompositeSignature.SIGNATURE_SIZE, "SIG");
        }
        if (r.position() - start != length) {
            throw new MalformedPacketException("HDR length mismatch");
        }
        return new MailHeader(flags, rcpt, msize, mhash, pairSecret, pairFrom, senderKey, reserve, kh, hc,
                sig);
    }

    /** Encoded length for the given flags. */
    public static int sizeFor(int flags) {
        return BASE_SIZE + ((flags & FLAG_PAIR) != 0 ? PAIR_SIZE : 0) + ((flags & FLAG_SIGNED) != 0 ? SIGNED_SIZE : 0)
                + ((flags & FLAG_REPLACED) != 0 ? REPLACED_SIZE : 0);
    }

    public int size() {
        return sizeFor(flags);
    }

    void write(ByteWriter w) {
        w.u8(flags).bytes32(recipient).u32(messageSize).bytes32(messageHash);
        if (isPair()) {
            w.bytes32(pairSecret).u32(pairFrom);
        }
        if (isSigned()) {
            w.bytes(senderKey.encoded()).bytes(senderReserve);
            if (isReplaced()) {
                w.bytes(senderKeyHash).bytes32(succession);
            }
            w.bytes(signature);
        }
    }

    /** The signed data: {@code MSID ‖ u16(NFR) ‖ FLAGS ‖ RCPT ‖ MSIZE ‖ MHASH ‖ (PAIRSEC ‖ PAIRFROM) ‖ SRH ‖ (SKH ‖ SHC)}. */
    public byte[] signedData(Bytes32 msid, int nfr) {
        ByteWriter w = new ByteWriter(200).bytes32(msid).u16(nfr).u8(flags).bytes32(recipient).u32(messageSize)
                .bytes32(messageHash);
        if (isPair()) {
            w.bytes32(pairSecret).u32(pairFrom);
        }
        if (isSigned()) {
            w.bytes(senderReserve); // or whoever gets the mail could make it one of another address
        }
        if (isReplaced()) {
            w.bytes(senderKeyHash).bytes32(succession);
        }
        return w.toByteArray();
    }

    /**
     * Receiver check of the signature (spec 7.2, MUST for SIGNED mail).
     *
     * @throws InvalidPacketException if the header is signed and the signature is wrong
     */
    public void verifySignature(Bytes32 msid, int nfr) throws InvalidPacketException {
        if (isSigned() && !CompositeSignature.verify(senderKey, Labels.CTX_MAIL, signedData(msid, nfr), signature)) {
            throw new InvalidPacketException("bad mail signature");
        }
    }

    public boolean isSigned() {
        return (flags & FLAG_SIGNED) != 0;
    }

    /**
     * Whether the signer says they have replaced their signing key. Then the
     * signature alone does not show that it is {@link #senderAddress}: it also
     * takes the certificate {@link #succession}, see {@link #verifyWith}.
     */
    public boolean isReplaced() {
        return (flags & FLAG_REPLACED) != 0;
    }

    /** Whether the certificate stands at the beginning of MSG_ALL. */
    public boolean hasCertificate() {
        return (flags & FLAG_CERTIFICATE) != 0;
    }

    /** {@code SHC}: {@code HC} of the certificate for the signing key, or {@code null}. */
    public Bytes32 succession() {
        return succession;
    }

    /** Whether the mail is signed with the key that {@code s}, already verified, names for the sender's address. */
    public void verifyWith(Succession s) throws InvalidPacketException {
        if (!isReplaced() || !s.hash().equals(succession) || !s.signingKey().equals(senderKey)
                || !s.address().equals(senderAddress())) {
            throw new InvalidPacketException("the certificate is not that of the signer");
        }
    }

    /** Whether the PAIR flag is set. Use {@link #trustedPairSecret()} to act on it. */
    public boolean isPair() {
        return (flags & FLAG_PAIR) != 0;
    }

    /**
     * {@code PAIRSEC} if the recipient may accept it: only from signed mail
     * (spec 9.1, MUST). The caller must still have verified the signature and
     * checked that the sender is who it expects. Unsigned mail can carry a PAIR
     * flag, which is ignored, not an error.
     */
    public Bytes32 trustedPairSecret() {
        return isSigned() ? pairSecret : null;
    }

    public int flags() {
        return flags;
    }

    /** {@code RCPT}: the recipient's {@code AH}. */
    public Bytes32 recipient() {
        return recipient;
    }

    /** {@code MSIZE}. */
    public long messageSize() {
        return messageSize;
    }

    /** {@code MHASH}. */
    public Bytes32 messageHash() {
        return messageHash;
    }

    /** {@code PAIRSEC}, or {@code null}. */
    public Bytes32 pairSecret() {
        return pairSecret;
    }

    /** {@code PAIRFROM}; 0 without PAIR. */
    public long pairFrom() {
        return pairFrom;
    }

    /** {@code SSIGPK}, or {@code null} for anonymous mail. */
    public CompositeSignature.PublicKey senderKey() {
        return senderKey;
    }

    /**
     * The sender's address computed from {@code SSIGPK} (or {@code SKH}) and {@code SRH}, or {@code null} for
     * anonymous mail. With {@link #isReplaced} it is only claimed, as long as {@link #verifyWith} was not called.
     */
    public Address senderAddress() {
        return senderKey == null ? null : isReplaced() ? Address.of(senderKeyHash, senderReserve)
                : Address.of(senderKey, senderReserve);
    }

    /** {@code SIG}, or {@code null}. */
    public byte[] signature() {
        return signature == null ? null : signature.clone();
    }
}
