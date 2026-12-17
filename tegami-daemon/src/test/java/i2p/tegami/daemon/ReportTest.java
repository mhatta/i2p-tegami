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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class ReportTest {
    @Test
    void percentiles() {
        List<Long> v = List.of(5L, 1L, 4L, 2L, 3L);
        assertEquals(3, Report.percentile(v, 50));
        assertEquals(5, Report.percentile(v, 95));
        assertEquals(1, Report.percentile(v, 0));
        assertEquals(0, Report.percentile(List.of(), 50));
        assertEquals("40.0 %", Report.percent(2, 5));
        assertEquals("-", Report.percent(0, 0));
    }

    @Test
    void markdownTable() {
        String t = new Report().table(List.of("a", "b"), List.of(List.of(1, "x"))).toString();
        assertTrue(t.contains("| a | b |\n| --- | --- |\n| 1 | x |"), t);
    }

    @Test
    void powBenchmarkRuns() {
        Report r = new Report();
        PowBenchmark.run(8, 10, 2, r);
        assertTrue(r.toString().contains("| 8 |") && r.toString().contains("| 10 |"), r.toString());
    }
}
