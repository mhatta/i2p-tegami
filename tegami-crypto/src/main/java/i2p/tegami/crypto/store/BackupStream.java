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

package i2p.tegami.crypto.store;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.SecureRandom;
import java.util.Arrays;

import i2p.tegami.crypto.Bytes;
import i2p.tegami.crypto.DecryptionException;
import i2p.tegami.crypto.Hkdf;
import i2p.tegami.crypto.Labels;
import i2p.tegami.crypto.NoncedAead;

/**
 * The outside of a backup (spec appendix A.4): a stream of any length under a
 * password of its own, so that the file can be kept anywhere.
 *
 * <pre>
 * SOB    bytes[4]   "TGbk"
 * VER    u8         0x01
 * KDF    bytes[34]  Argon2id parameters, as in derivparams
 * FSALT  bytes[32]  random
 * then the content in pieces of 65,536 bytes, the last one of 0 to 65,536:
 *        ChaCha20-Poly1305.Encrypt(BK, N, AAD, piece)
 *
 * MK  = Argon2id(password, KDF)
 * BK  = HKDF-SHA256(ikm = MK, salt = FSALT, info = "tegami/backup/v1", L = 32)
 * N   = 0x00 × 3 ‖ u64(number of the piece, from 0) ‖ u8(1 for the last piece, else 0)
 * AAD = everything before the pieces
 * </pre>
 *
 * The number and the mark of the last piece are in the nonce, so that pieces
 * cannot be left out, exchanged, or cut off at the end without notice.
 * Whoever does not know the password sees how long the content is, and no more.
 */
public final class BackupStream {
    public static final int PIECE = 65_536;
    private static final byte[] SOB = {'T', 'G', 'b', 'k'};
    private static final int VERSION = 0x01;
    private static final int HEADER = 4 + 1 + KdfParameters.ENCODED_SIZE + StoreCipher.FSALT_SIZE;
    /** A file from elsewhere says how much memory it takes to open: no more than this. */
    static final int MAX_MEMORY_KIB = 256 * 1024;

    private BackupStream() {
    }

    private static byte[] key(byte[] password, KdfParameters kdf, byte[] fsalt) {
        MasterKey mk = MasterKey.derive(password, kdf);
        byte[] raw = mk.bytes();
        try {
            return Hkdf.key(raw, fsalt, Labels.BACKUP);
        } finally {
            Bytes.zeroize(raw);
            mk.destroy();
        }
    }

    private static byte[] nonce(long number, boolean last) {
        return Bytes.concat(new byte[3], Bytes.u64(number), Bytes.u8(last ? 1 : 0));
    }

    /**
     * What is written to the stream goes to {@code out}, encrypted. It is a
     * backup only once the stream is closed, which leaves {@code out} open.
     */
    public static OutputStream encrypt(OutputStream out, byte[] password, KdfParameters kdf, SecureRandom random)
            throws IOException {
        byte[] fsalt = new byte[StoreCipher.FSALT_SIZE];
        random.nextBytes(fsalt);
        byte[] header = Bytes.concat(SOB, Bytes.u8(VERSION), kdf.encode(), fsalt);
        out.write(header);
        return new Encrypting(out, key(password, kdf, fsalt), header);
    }

    /** The next {@code n} bytes, or those up to the end if there are fewer; {@code readNBytes}, which Android before 13 lacks. */
    public static byte[] read(InputStream in, int n) throws IOException {
        byte[] out = new byte[Math.min(n, 64 * 1024)]; // n may be a lie
        int have = 0;
        while (true) {
            have += fill(in, out, have);
            if (have < out.length || have == n) {
                return have == out.length ? out : Arrays.copyOf(out, have);
            }
            out = Arrays.copyOf(out, (int) Math.min(n, 2L * out.length));
        }
    }

    /** Reads until {@code b} is full or nothing is left, and says how much that was. */
    private static int fill(InputStream in, byte[] b, int from) throws IOException {
        int at = from;
        while (at < b.length) {
            int n = in.read(b, at, b.length - at);
            if (n < 0) {
                break;
            }
            at += n;
        }
        return at - from;
    }

    /**
     * The content of a backup.
     *
     * @throws BackupException if it is none; reading throws it if the file is damaged
     * @throws PasswordIncorrectException if the password is wrong, or the beginning is damaged
     */
    public static InputStream decrypt(InputStream in, byte[] password) throws IOException, PasswordIncorrectException {
        byte[] header = read(in, HEADER);
        if (header.length < 5 || !Arrays.equals(Bytes.slice(header, 0, 4), SOB)) {
            throw new BackupException("this is not a backup of Tegami");
        }
        if (header[4] != VERSION) {
            throw new BackupException("a backup of a newer version of Tegami", true);
        }
        if (header.length < HEADER) {
            throw new BackupException("the backup is cut off");
        }
        KdfParameters kdf;
        try {
            kdf = KdfParameters.decode(Bytes.slice(header, 5, KdfParameters.ENCODED_SIZE));
        } catch (IOException e) {
            throw new BackupException("the backup is damaged: " + e.getMessage());
        }
        if (kdf.memoryKiB() > MAX_MEMORY_KIB) {
            throw new BackupException("the backup is damaged: it asks for " + kdf.memoryKiB() + " KiB of memory");
        }
        byte[] fsalt = Bytes.slice(header, HEADER - StoreCipher.FSALT_SIZE, StoreCipher.FSALT_SIZE);
        Decrypting d = new Decrypting(in, key(password, kdf, fsalt), header);
        try {
            d.next();
        } catch (BackupException e) {
            d.close();
            throw new PasswordIncorrectException();
        }
        return d;
    }

    private static final class Encrypting extends OutputStream {
        private final OutputStream out;
        private final byte[] key;
        private final byte[] header;
        private final byte[] piece = new byte[PIECE];
        private int filled;
        private long number;
        private boolean closed;

        Encrypting(OutputStream out, byte[] key, byte[] header) {
            this.out = out;
            this.key = key;
            this.header = header;
        }

        @Override
        public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            if (closed) {
                throw new IOException("closed");
            }
            while (len > 0) {
                if (filled == PIECE) {
                    flushPiece(false); // only now is it known that it is not the last
                }
                int n = Math.min(len, PIECE - filled);
                System.arraycopy(b, off, piece, filled, n);
                filled += n;
                off += n;
                len -= n;
            }
        }

        private void flushPiece(boolean last) throws IOException {
            byte[] plain = Arrays.copyOf(piece, filled);
            out.write(NoncedAead.encrypt(key, nonce(number++, last), header, plain));
            Bytes.zeroize(plain);
            filled = 0;
        }

        @Override
        public void close() throws IOException {
            if (!closed) {
                closed = true;
                try {
                    flushPiece(true);
                    out.flush();
                } finally {
                    Bytes.zeroize(key);
                    Bytes.zeroize(piece);
                }
            }
        }
    }

    private static final class Decrypting extends InputStream {
        private final InputStream in;
        private final byte[] key;
        private final byte[] header;
        private final byte[] sealed = new byte[PIECE + NoncedAead.TAG_SIZE + 1];
        /** How much of the next piece is there already: one byte is read ahead to see which one is the last. */
        private int ahead;
        private byte[] piece = new byte[0];
        private int at;
        private long number;
        private boolean last;

        Decrypting(InputStream in, byte[] key, byte[] header) {
            this.in = in;
            this.key = key;
            this.header = header;
        }

        void next() throws IOException {
            int n = ahead + fill(in, sealed, ahead);
            last = n < sealed.length;
            int size = last ? n : n - 1;
            try {
                piece = NoncedAead.decrypt(key, nonce(number++, last), header, Arrays.copyOf(sealed, size));
            } catch (DecryptionException e) {
                throw new BackupException("the backup is damaged or cut off");
            }
            at = 0;
            if (!last) {
                sealed[0] = sealed[n - 1];
                ahead = 1;
            }
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            while (at == piece.length) {
                if (last) {
                    return -1;
                }
                next();
            }
            int n = Math.min(len, piece.length - at);
            System.arraycopy(piece, at, b, off, n);
            at += n;
            return n;
        }

        /** Erases the key; the stream it reads from stays open. */
        @Override
        public void close() {
            Bytes.zeroize(key);
            Bytes.zeroize(piece);
        }
    }
}
