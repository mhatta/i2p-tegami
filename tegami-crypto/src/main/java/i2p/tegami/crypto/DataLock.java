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

import java.io.Closeable;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Keeps two programs, or two copies of one, from working on the same data
 * directory: they would overwrite each other's files and run two nodes with
 * one I2P destination. The lock is on the file {@code lock} in the directory
 * and ends with the process, however that ends; the file itself stays and
 * means nothing.
 */
public final class DataLock implements Closeable {
    /** Another program, or this one a second time, uses the directory. */
    public static final class InUseException extends IOException {
        InUseException(Path dir) {
            super(dir + " is in use by another Tegami program");
        }
    }

    private final FileChannel channel;

    private DataLock(FileChannel channel) {
        this.channel = channel;
    }

    /** Takes the lock of {@code dir}, which is made if it does not exist. */
    public static DataLock take(Path dir) throws IOException {
        Files.createDirectories(dir);
        FileChannel ch = FileChannel.open(dir.resolve("lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock lock;
        try {
            lock = ch.tryLock();
        } catch (OverlappingFileLockException e) { // held in this process
            lock = null;
        } catch (IOException e) {
            // some network file systems have no locks: better without one than not at all
            Logger.getLogger(DataLock.class.getName()).log(Level.WARNING, "cannot lock " + dir, e);
            return new DataLock(ch);
        }
        if (lock == null) {
            ch.close();
            throw new InUseException(dir);
        }
        return new DataLock(ch);
    }

    /** Gives the directory free. */
    @Override
    public void close() throws IOException {
        channel.close();
    }
}
