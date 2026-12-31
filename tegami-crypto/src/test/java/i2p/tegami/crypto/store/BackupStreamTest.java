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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.SecureRandom;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

import i2p.tegami.crypto.Bytes;

class BackupStreamTest {
    private static final SecureRandom R = new SecureRandom();
    private static final byte[] PW = Bytes.ascii("correct horse");
    private static final int HEADER = 71;
    private static final int SEALED = BackupStream.PIECE + 16;

    private static KdfParameters cheap(int memory) {
        byte[] salt = new byte[KdfParameters.SALT_SIZE];
        R.nextBytes(salt);
        return new KdfParameters(memory, 1, 1, salt);
    }

    private static byte[] encrypt(byte[] content) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (OutputStream e = BackupStream.encrypt(out, PW, cheap(8), R)) {
            for (int at = 0; at < content.length; ) { // in pieces that do not fit the file's
                int n = Math.min(content.length - at, 1 + R.nextInt(50_000));
                e.write(content, at, n);
                at += n;
            }
        }
        return out.toByteArray();
    }

    private static byte[] decrypt(byte[] file) throws Exception {
        try (InputStream in = BackupStream.decrypt(new ByteArrayInputStream(file), PW)) {
            return in.readAllBytes();
        }
    }

    @Test
    void anyLength() throws Exception {
        for (int n : new int[] {0, 1, BackupStream.PIECE - 1, BackupStream.PIECE, BackupStream.PIECE + 1, 3 * BackupStream.PIECE}) {
            byte[] content = new byte[n];
            R.nextBytes(content);
            byte[] file = encrypt(content);
            assertEquals(HEADER + n + 16 * Math.max(1, (n + BackupStream.PIECE - 1) / BackupStream.PIECE), file.length);
            assertArrayEquals(content, decrypt(file), n + " bytes");
        }
    }

    @Test
    void nothingChangedGetsThrough() throws Exception {
        byte[] content = new byte[3 * BackupStream.PIECE + 100];
        R.nextBytes(content);
        byte[] file = encrypt(content);
        int second = HEADER + SEALED;
        int third = second + SEALED;
        byte[][] bad = {
            Arrays.copyOf(file, file.length - 1),
            Arrays.copyOf(file, third), // cut off after a whole piece
            Arrays.copyOf(file, third + SEALED), // only the last piece is missing
            Bytes.concat(file, new byte[1]),
            Bytes.concat(Arrays.copyOf(file, second), Arrays.copyOfRange(file, third, file.length)),
            Bytes.concat(Arrays.copyOf(file, second), Arrays.copyOfRange(file, third, third + SEALED),
                    Arrays.copyOfRange(file, second, third), Arrays.copyOfRange(file, third + SEALED, file.length)),
            changed(file, second + 5),
            changed(file, file.length - 1)};
        for (int i = 0; i < bad.length; i++) {
            byte[] b = bad[i];
            assertFalse(assertThrows(BackupException.class, () -> decrypt(b), "case " + i).newer());
        }
        for (int at : new int[] {30, 60, HEADER, HEADER + 100}) { // the salts, and the first piece
            assertThrows(PasswordIncorrectException.class, () -> decrypt(changed(file, at)), "byte " + at);
        }
    }

    private static byte[] changed(byte[] file, int at) {
        byte[] b = file.clone();
        b[at] ^= 1;
        return b;
    }

    @Test
    void whatIsNoBackupIsSaidToBeNone() throws Exception {
        byte[] file = encrypt(new byte[10]);
        for (byte[] b : new byte[][] {{}, Bytes.ascii("TGb"), Bytes.ascii("PK this is something else entirely"), changed(file, 0),
            Arrays.copyOf(file, 30), changed(file, 5)}) {
            assertFalse(assertThrows(BackupException.class, () -> decrypt(b)).newer());
        }
        file[4] = 2;
        assertTrue(assertThrows(BackupException.class, () -> decrypt(file)).newer());
        // it must not make this computer run out of memory
        byte[] greedy = encrypt(new byte[10]);
        System.arraycopy(Bytes.u32(BackupStream.MAX_MEMORY_KIB + 1), 0, greedy, 5 + 6, 4);
        assertThrows(BackupException.class, () -> decrypt(greedy));
    }

    /** It stands for {@code readNBytes}, which Android before 13 lacks. */
    @Test
    void readsWhatIsThereAndNoMore() throws Exception {
        byte[] content = new byte[300_000];
        R.nextBytes(content);
        for (int n : new int[] {0, 1, 65_535, 65_536, 65_537, 131_072, 299_999, 300_000}) {
            InputStream in = dripping(content);
            assertArrayEquals(Arrays.copyOf(content, n), BackupStream.read(in, n));
            assertEquals(n == content.length ? -1 : content[n] & 0xff, in.read(), "nothing after them is taken");
        }
        // a size out of a damaged file: what is there, without the memory for what is not
        assertArrayEquals(content, BackupStream.read(dripping(content), Integer.MAX_VALUE));
        assertEquals(0, BackupStream.read(dripping(new byte[0]), 10).length);
    }

    /** Gives at most 1,000 bytes at a time, as files of other apps may. */
    private static InputStream dripping(byte[] content) {
        return new java.io.FilterInputStream(new ByteArrayInputStream(content)) {
            @Override
            public int read(byte[] b, int at, int n) throws IOException {
                return super.read(b, at, Math.min(n, 1000));
            }
        };
    }
}
