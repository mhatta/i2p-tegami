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

package i2p.tegami.crypto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.File;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DataLockTest {
    @TempDir
    Path tmp;

    @Test
    void onceInThisProcess() throws Exception {
        Path dir = tmp.resolve("data");
        DataLock first = DataLock.take(dir);
        assertThrows(DataLock.InUseException.class, () -> DataLock.take(dir));
        DataLock.take(tmp.resolve("other")).close();
        first.close();
        DataLock.take(dir).close();
    }

    @Test
    void onceInAnotherProcess() throws Exception {
        DataLock lock = DataLock.take(tmp);
        assertEquals(3, tryElsewhere());
        lock.close();
        assertEquals(0, tryElsewhere());
    }

    private int tryElsewhere() throws Exception {
        return new ProcessBuilder(System.getProperty("java.home") + File.separator + "bin" + File.separator + "java",
                "-cp", System.getProperty("java.class.path"), Other.class.getName(), tmp.toString())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor();
    }

    /** Tries to take the lock in a process of its own. */
    static final class Other {
        public static void main(String[] args) throws Exception {
            try {
                DataLock.take(Path.of(args[0])).close();
                System.exit(0);
            } catch (DataLock.InUseException e) {
                System.exit(3);
            }
        }
    }
}
