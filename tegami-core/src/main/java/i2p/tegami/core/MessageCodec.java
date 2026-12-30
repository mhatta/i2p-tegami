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

package i2p.tegami.core;

import java.io.ByteArrayOutputStream;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.InvalidPacketException;
import i2p.tegami.protocol.MalformedPacketException;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.protocol.data.Fragment;
import i2p.tegami.protocol.data.MailHeader;
import i2p.tegami.protocol.data.Succession;

/**
 * From a message to fragments and back (spec 7.2). The message is
 * compressed with Deflate when that makes it smaller ({@code CALG} 1, else
 * 0), split so that fragment 0 carries the sender information, and each
 * fragment is padded to the fixed size when it is sealed.
 */
final class MessageCodec {
    /** Upper bound on an inflated message, against compression bombs. */
    static final int MAX_MESSAGE = 64 << 20;
    /** Up to this size any compression ratio is taken; above it, at most {@link #MAX_RATIO}. */
    static final int FREE_SIZE = 4 << 20;
    static final int MAX_RATIO = 50;

    private MessageCodec() {
    }

    /**
     * Splits a message into fragments, each with its own random {@code DA}.
     *
     * @param signer the sender's key for a signed mail, or {@code null} for anonymous
     * @param signerReserve {@code RH} of the sender, or {@code null} for anonymous
     * @param pairSecret the private mailbox secret to offer, or {@code null}; only with a signer
     * @param maxFragments the limit for this mailbox ({@code MAX_FRAGMENTS} or {@code PUB_MAX_FRAGMENTS})
     */
    static List<Fragment> encode(byte[] message, Bytes32 msid, Bytes32 recipient,
            CompositeSignature.PrivateKey signer, byte[] signerReserve, Bytes32 pairSecret, long pairFrom, ProtocolParams params,
            int maxFragments, SecureRandom random) throws MailException {
        return encode(message, msid, recipient, signer, signerReserve, null, false, pairSecret, pairFrom, params, maxFragments,
                random);
    }

    /**
     * As above, for a signer who may have replaced their signing key.
     *
     * @param certificate that of {@code signer}; {@code null} if it is the first key
     * @param attached whether it goes along with the mail, for a recipient who may not know it
     */
    static List<Fragment> encode(byte[] message, Bytes32 msid, Bytes32 recipient,
            CompositeSignature.PrivateKey signer, byte[] signerReserve, Succession certificate, boolean attached,
            Bytes32 pairSecret, long pairFrom, ProtocolParams params, int maxFragments, SecureRandom random) throws MailException {
        byte[] deflated = deflated(message);
        int calg = deflated != null ? Fragment.CALG_DEFLATE : Fragment.CALG_NONE;
        byte[] all = deflated != null ? deflated : message;
        if (attached) {
            all = Bytes.concat(certificate.encode(), all);
        }

        int flags = signer == null ? 0
                : MailHeader.FLAG_SIGNED | (pairSecret != null ? MailHeader.FLAG_PAIR : 0)
                        | (certificate != null ? MailHeader.FLAG_REPLACED : 0)
                        | (attached ? MailHeader.FLAG_CERTIFICATE : 0);
        int size = params.fragmentSize();
        int first = size - Fragment.FIXED_SIZE - MailHeader.sizeFor(flags);
        int rest = size - Fragment.FIXED_SIZE;
        long nfr = count(all.length, flags, params);
        if (nfr > maxFragments) {
            throw new MessageTooLargeException(nfr, maxFragments);
        }
        Bytes32 hash = MailHeader.messageHash(calg, all);
        MailHeader header = signer == null ? MailHeader.anonymous(recipient, all.length, hash)
                : MailHeader.signed(signer, signerReserve, certificate, attached, msid, (int) nfr, recipient, all.length, hash,
                        pairSecret, pairFrom, random);
        List<Fragment> out = new ArrayList<>();
        int off = 0;
        for (int i = 0; i < nfr; i++) {
            int n = Math.min(i == 0 ? first : rest, all.length - off);
            out.add(new Fragment(msid, Bytes32.random(random), i, (int) nfr, i == 0 ? header : null, calg,
                    Arrays.copyOfRange(all, off, off + n)));
            off += n;
        }
        return out;
    }

    /** The compressed message, or {@code null} if it goes as it is. */
    private static byte[] deflated(byte[] message) {
        byte[] d = deflate(message);
        // one the recipient would take for a compression bomb goes uncompressed
        boolean bomb = message.length > FREE_SIZE && message.length > (long) d.length * MAX_RATIO;
        return d.length < message.length && !bomb ? d : null;
    }

    private static long count(int length, int flags, ProtocolParams params) {
        int rest = params.fragmentSize() - Fragment.FIXED_SIZE;
        int first = rest - MailHeader.sizeFor(flags);
        return length <= first ? 1 : 1 + ((long) length - first + rest - 1) / rest;
    }

    /**
     * Into how many fragments {@link #encode} would cut a message. It is not
     * compressed to find out if it fits {@code enough} as it is; the number is
     * then an upper bound.
     */
    static long fragments(byte[] message, boolean signed, boolean replaced, boolean certificate,
            ProtocolParams params, int enough) {
        int flags = (signed ? MailHeader.FLAG_SIGNED | MailHeader.FLAG_PAIR : 0)
                | (replaced ? MailHeader.FLAG_REPLACED : 0) | (certificate ? MailHeader.FLAG_CERTIFICATE : 0);
        int more = certificate ? Succession.SIZE : 0;
        long n = count(message.length + more, flags, params);
        if (n <= enough) {
            return n;
        }
        byte[] d = deflated(message);
        return d == null ? n : count(d.length + more, flags, params);
    }

    /**
     * A message put back together, with the sender information of fragment 0.
     *
     * @param certificate the one that came along for the signing key, not checked yet; or {@code null}
     */
    record Assembled(byte[] message, MailHeader header, Succession certificate) {
    }

    /**
     * Puts the fragments of one message back together and checks it (spec
     * 7.2): every fragment present, the same {@code NFR} and {@code CALG},
     * {@code RCPT} is ours, {@code MSIZE} and {@code MHASH} match, and the
     * signature is valid if there is one.
     *
     * @param fragments all {@code NFR} fragments, in any order
     */
    static Assembled assemble(List<Fragment> fragments, Bytes32 me) throws MailException {
        if (fragments.isEmpty()) {
            throw new MailException("no fragments");
        }
        int nfr = fragments.get(0).nfr();
        Fragment[] byId = new Fragment[nfr];
        for (Fragment f : fragments) {
            if (f.nfr() != nfr || f.calg() != fragments.get(0).calg() || !f.msid().equals(fragments.get(0).msid())
                    || byId[f.frid()] != null) {
                throw new MailException("fragments do not belong together");
            }
            byId[f.frid()] = f;
        }
        MailHeader h = byId[0] == null ? null : byId[0].header();
        if (h == null) {
            throw new MailException("fragment 0 has no sender information");
        }
        if (!h.recipient().equals(me)) {
            throw new MailException("addressed to someone else");
        }
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        for (Fragment f : byId) {
            if (f == null) {
                throw new MailException("fragment missing");
            }
            Bytes.append(all, f.message());
        }
        byte[] msg = all.toByteArray();
        int calg = byId[0].calg();
        if (msg.length != h.messageSize() || !MailHeader.messageHash(calg, msg).equals(h.messageHash())) {
            throw new MailException("MSIZE or MHASH does not match");
        }
        if (h.isSigned()) {
            try {
                h.verifySignature(byId[0].msid(), nfr);
            } catch (InvalidPacketException e) {
                throw new MailException("bad signature", e);
            }
        }
        Succession certificate = null;
        if (h.hasCertificate()) {
            if (msg.length < Succession.SIZE) {
                throw new MailException("no room for the certificate");
            }
            try {
                certificate = Succession.decode(Arrays.copyOf(msg, Succession.SIZE));
            } catch (MalformedPacketException e) {
                throw new MailException("bad certificate", e);
            }
            msg = Arrays.copyOfRange(msg, Succession.SIZE, msg.length);
        }
        return new Assembled(calg == Fragment.CALG_DEFLATE ? inflate(msg) : msg, h, certificate);
    }

    static byte[] deflate(byte[] data) {
        Deflater d = new Deflater(Deflater.BEST_COMPRESSION, true);
        try {
            d.setInput(data);
            d.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            while (!d.finished()) {
                out.write(buf, 0, d.deflate(buf));
            }
            return out.toByteArray();
        } finally {
            d.end();
        }
    }

    /** Raw Deflate (RFC 1951), at most {@link #MAX_MESSAGE} bytes out. */
    static byte[] inflate(byte[] data) throws MailException {
        Inflater inf = new Inflater(true);
        try {
            inf.setInput(data);
            long limit = Math.min(MAX_MESSAGE, Math.max(FREE_SIZE, (long) data.length * MAX_RATIO));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) {
                    throw new MailException("truncated Deflate data");
                }
                out.write(buf, 0, n);
                if (out.size() > limit) {
                    throw new MailException("message too large after decompression");
                }
            }
            return out.toByteArray();
        } catch (DataFormatException e) {
            throw new MailException("bad Deflate data", e);
        } finally {
            inf.end();
        }
    }
}
