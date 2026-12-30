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

package i2p.tegami.daemon;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Every single result as a line of CSV, for statistics over many runs. Lines
 * are flushed as they come, so that a run that is cut short leaves what it had.
 *
 * <p>{@code detail} holds {@code name=value} pairs, separated by semicolons.
 */
final class RawLog implements AutoCloseable {
    static final String HEADER = "measurement,step,index,size,start_unix_ms,ms,ok,detail";
    private final Writer w; // null: nothing is kept
    private final String measurement;

    private RawLog(Writer w, String measurement) {
        this.w = w;
        this.measurement = measurement;
    }

    /** @param file where to write, or null for nowhere; an old file is replaced */
    static RawLog open(Path file, String measurement) throws IOException {
        if (file == null) {
            return new RawLog(null, measurement);
        }
        RawLog l = new RawLog(Files.newBufferedWriter(file, StandardCharsets.UTF_8), measurement);
        l.write(HEADER);
        return l;
    }

    /** @param ms how long it took, or null if it never ended (a datagram that was lost) */
    void row(String step, int index, int size, long startUnixMillis, Long ms, boolean ok, String detail)
            throws IOException {
        write(measurement + "," + step + "," + index + "," + size + "," + startUnixMillis + ","
                + (ms == null ? "" : ms) + "," + (ok ? 1 : 0) + "," + detail);
    }

    private void write(String line) throws IOException {
        if (w != null) {
            w.write(line + "\n");
            w.flush();
        }
    }

    @Override
    public void close() throws IOException {
        if (w != null) {
            w.close();
        }
    }
}
