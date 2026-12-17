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

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.ProofOfWork;

/**
 * How long proof of work takes on this machine (implementation plan,
 * section 6: {@code POW_FLOOR} and the default {@code POW}). The target is at
 * most 5 seconds per mail on the slowest device; a public-mailbox mail of
 * {@code n} fragments needs {@code n} proofs.
 */
final class PowBenchmark {
    private PowBenchmark() {
    }

    static void run(int minBits, int maxBits, int samples, Report out) {
        SecureRandom r = new SecureRandom();
        out.heading("Proof of work on this machine");
        out.line("Java " + System.getProperty("java.version") + ", " + System.getProperty("os.arch") + ", "
                + Runtime.getRuntime().availableProcessors() + " processors; " + samples
                + " proofs per difficulty, one thread.");
        out.line("");
        List<List<Object>> rows = new ArrayList<>();
        for (int bits = minBits; bits <= maxBits; bits += 2) {
            List<Long> times = new ArrayList<>();
            for (int i = 0; i < samples; i++) {
                Bytes32 mbx = Bytes32.random(r);
                Bytes32 key = Bytes32.random(r);
                long t = System.nanoTime();
                ProofOfWork.compute(mbx, key, bits);
                times.add((System.nanoTime() - t) / 1000);
            }
            long sum = 0;
            for (long t : times) {
                sum += t;
            }
            long mean = sum / samples;
            rows.add(List.of(bits, String.format("%.1f ms", mean / 1000.0),
                    String.format("%.1f ms", Report.percentile(times, 50) / 1000.0),
                    String.format("%.1f ms", Report.percentile(times, 95) / 1000.0),
                    String.format("%.2f s", mean * 16 / 1e6)));
        }
        out.table(List.of("bits", "mean", "median", "95th percentile", "16 fragments (mean)"), rows);
    }
}
