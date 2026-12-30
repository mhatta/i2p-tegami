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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What was measured, one line each: when, what, in which variant, whether it
 * worked, and how long it took or how many there were. Never whom it was
 * measured with: such a file can be shown to others. Each line is in the file
 * at once, so that a run that is stopped is not lost, and the files of several runs
 * give one report.
 */
final class Samples {
    /** @param value milliseconds, or a number of things if {@code what} begins with {@code #} */
    record Sample(Instant time, String what, String variant, boolean ok, long value) {
        String line() {
            return time + "," + what + "," + variant + "," + (ok ? 1 : 0) + "," + value + "\n";
        }

        static Sample parse(String line) {
            String[] f = line.split(",", -1);
            if (f.length != 5) {
                throw new IllegalArgumentException("not a line of measurements: " + line);
            }
            return new Sample(Instant.parse(f[0]), f[1], f[2], f[3].equals("1"), Long.parseLong(f[4]));
        }
    }

    static final String HEADER = "time,what,variant,ok,value\n";
    private final List<Sample> all = new ArrayList<>();
    private final Path file;

    /** @param file where to append them, or {@code null} */
    Samples(Path file) throws IOException {
        this.file = file;
        if (file != null && !Files.exists(file)) {
            Files.writeString(file, HEADER, StandardCharsets.US_ASCII, StandardOpenOption.CREATE_NEW);
        }
    }

    static Samples read(List<Path> files) throws IOException {
        Samples s = new Samples(null);
        for (Path f : files) {
            for (String l : Files.readAllLines(f, StandardCharsets.US_ASCII)) {
                if (!l.isBlank() && !(l + "\n").equals(HEADER)) {
                    s.all.add(Sample.parse(l));
                }
            }
        }
        return s;
    }

    synchronized void add(long now, String what, Object variant, boolean ok, long value) throws IOException {
        Sample s = new Sample(Instant.ofEpochMilli(now), what, String.valueOf(variant), ok, value);
        all.add(s);
        if (file != null) {
            Files.writeString(file, s.line(), StandardCharsets.US_ASCII, StandardOpenOption.APPEND);
        }
    }

    synchronized List<Sample> of(String what, Object variant) {
        return all.stream().filter(s -> s.what().equals(what) && s.variant().equals(String.valueOf(variant))).toList();
    }

    /**
     * The range in which a rate lies with 95 % confidence, in percent (Wilson):
     * 10 of 10 does not mean that it always works.
     */
    static String range(long ok, long n) {
        if (n == 0) {
            return "-";
        }
        double z = 1.96;
        double p = (double) ok / n;
        double d = 1 + z * z / n;
        double mid = (p + z * z / (2 * n)) / d;
        double half = z * Math.sqrt(p * (1 - p) / n + z * z / (4.0 * n * n)) / d;
        return String.format("%.0f to %.0f %%", 100 * Math.max(0, mid - half), 100 * Math.min(1, mid + half));
    }

    synchronized void report(Report out) {
        if (all.isEmpty()) {
            out.line("Nothing was measured.");
            return;
        }
        Map<String, List<Sample>> times = new LinkedHashMap<>();
        Map<String, List<Sample>> numbers = new LinkedHashMap<>();
        for (Sample s : all) {
            (s.what().startsWith("#") ? numbers : times).computeIfAbsent(s.what() + "," + s.variant(),
                    k -> new ArrayList<>()).add(s);
        }
        Instant first = all.stream().map(Sample::time).min(Instant::compareTo).orElseThrow();
        Instant last = all.stream().map(Sample::time).max(Instant::compareTo).orElseThrow();
        out.line("From " + first + " to " + last + ".");
        out.line("");
        List<List<Object>> rows = new ArrayList<>();
        times.forEach((k, l) -> {
            List<Long> good = l.stream().filter(Sample::ok).map(Sample::value).toList();
            rows.add(List.of(l.get(0).what(), l.get(0).variant(), l.size(), Report.percent(good.size(), l.size()),
                    range(good.size(), l.size()), Report.seconds(Report.percentile(good, 50)),
                    Report.seconds(Report.percentile(good, 90)), Report.seconds(Report.percentile(good, 100))));
        });
        if (!rows.isEmpty()) {
            out.table(List.of("what", "variant", "tried", "worked", "95 % confidence", "median", "90th percentile", "longest"),
                    rows);
        }
        List<List<Object>> counts = new ArrayList<>();
        numbers.forEach((k, l) -> {
            List<Long> v = l.stream().map(Sample::value).toList();
            counts.add(List.of(l.get(0).what().substring(1), l.get(0).variant(), Report.percentile(v, 0), Report.percentile(v, 50),
                    Report.percentile(v, 100)));
        });
        if (!counts.isEmpty()) {
            out.table(List.of("number of", "variant", "least", "median", "most"), counts);
        }
    }
}
