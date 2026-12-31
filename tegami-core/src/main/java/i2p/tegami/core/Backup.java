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

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

import i2p.tegami.crypto.store.BackupException;
import i2p.tegami.crypto.store.BackupStream;
import i2p.tegami.crypto.store.KdfParameters;
import i2p.tegami.crypto.store.PasswordIncorrectException;
import i2p.tegami.crypto.store.StoreCipher;

/**
 * A backup of a {@link LocalStore}, in one file (spec appendix A.4): inside of
 * a {@link BackupStream},
 *
 * <pre>
 * MADE   u64   when it was made, in milliseconds
 * MOVED  u8    1 if the store it was made of was given up with it, else 0
 * then for each file of the store, "state" first:
 * NAME   u8 length ‖ bytes    TIME  u64, when it was last written    DATA  u32 length ‖ bytes
 * </pre>
 */
public final class Backup {
    /** No file of a store comes near this; the largest is a sent mail of 20 MB in Base64. */
    private static final int MAX_FILE = 256 * 1024 * 1024;

    private Backup() {
    }

    /** One file of the store. */
    record Entry(String name, long time, byte[] data) {
    }

    /** Writes a backup; it is one only once this is closed, which leaves the stream it writes to open. */
    public static final class Writer implements AutoCloseable {
        private final DataOutputStream out;

        public Writer(OutputStream out, byte[] password, KdfParameters kdf, SecureRandom random, long made, boolean moved)
                throws IOException {
            this.out = new DataOutputStream(BackupStream.encrypt(out, password, kdf, random));
            this.out.writeLong(made);
            this.out.writeByte(moved ? 1 : 0);
        }

        void add(Entry e) throws IOException {
            byte[] n = e.name().getBytes(StandardCharsets.UTF_8);
            out.writeByte(n.length); // the store has no longer ones than 127
            out.write(n);
            out.writeLong(e.time());
            out.writeInt(e.data().length);
            out.write(e.data());
        }

        @Override
        public void close() throws IOException {
            out.close();
        }
    }

    /** Reads a backup. */
    public static final class Reader implements AutoCloseable {
        private final DataInputStream in;
        private final long made;
        private final boolean moved;

        /**
         * @throws BackupException if this is no backup, or a newer version made it
         * @throws PasswordIncorrectException if the password is wrong
         */
        public Reader(InputStream in, byte[] password) throws IOException, PasswordIncorrectException {
            this.in = new DataInputStream(BackupStream.decrypt(in, password));
            this.made = whole(this.in::readLong);
            this.moved = whole(this.in::readByte) == 1;
        }

        /** When it was made, in milliseconds. */
        public long made() {
            return made;
        }

        /** Whether the store it was made of was given up with it. */
        public boolean moved() {
            return moved;
        }

        /** The next file, or {@code null} after the last. */
        Entry next() throws IOException {
            int n = in.read();
            if (n < 0) {
                return null;
            }
            if (n == 0 || n > StoreCipher.MAX_NAME) {
                throw new BackupException("the backup is damaged: bad name");
            }
            String name = new String(BackupStream.read(in, n), StandardCharsets.UTF_8);
            long time = whole(in::readLong);
            int size = whole(in::readInt);
            if (size < 0 || size > MAX_FILE) {
                throw new BackupException("the backup is damaged: bad size");
            }
            byte[] data = BackupStream.read(in, size);
            if (data.length != size) {
                throw new BackupException("the backup is damaged: a file is cut off");
            }
            return new Entry(name, time, data);
        }

        private interface Read<T> {
            T read() throws IOException;
        }

        private static <T> T whole(Read<T> r) throws IOException {
            try {
                return r.read();
            } catch (EOFException e) {
                throw new BackupException("the backup is damaged: it ends too early");
            }
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}
