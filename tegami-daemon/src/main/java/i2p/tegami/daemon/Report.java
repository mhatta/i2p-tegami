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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A Markdown report and the small statistics it needs. */
final class Report {
    private final StringBuilder b = new StringBuilder();

    Report heading(String h) {
        b.append("\n## ").append(h).append("\n\n");
        return this;
    }

    Report line(String s) {
        b.append(s).append('\n');
        return this;
    }

    Report table(List<String> header, List<List<Object>> rows) {
        b.append("| ").append(String.join(" | ", header)).append(" |\n|");
        for (int i = 0; i < header.size(); i++) {
            b.append(" --- |");
        }
        b.append('\n');
        for (List<Object> r : rows) {
            List<String> cells = new ArrayList<>();
            for (Object o : r) {
                cells.add(String.valueOf(o));
            }
            b.append("| ").append(String.join(" | ", cells)).append(" |\n");
        }
        b.append('\n');
        return this;
    }

    @Override
    public String toString() {
        return b.toString();
    }

    /** The p-th percentile (0 to 100) of the values, or 0 if there are none. */
    static long percentile(List<Long> values, double p) {
        if (values.isEmpty()) {
            return 0;
        }
        List<Long> s = new ArrayList<>(values);
        Collections.sort(s);
        int i = (int) Math.ceil(p / 100.0 * s.size()) - 1;
        return s.get(Math.max(0, Math.min(s.size() - 1, i)));
    }

    static String percent(long part, long whole) {
        return whole == 0 ? "-" : String.format("%.1f %%", 100.0 * part / whole);
    }

    static String seconds(long millis) {
        return String.format("%.1f s", millis / 1000.0);
    }
}
