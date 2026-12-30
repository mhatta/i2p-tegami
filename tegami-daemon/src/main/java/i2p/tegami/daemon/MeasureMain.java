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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import i2p.tegami.dht.DhtConfig;
import i2p.tegami.transport.i2cp.I2cpConfig;

/**
 * {@code tegami-measure}: the measurements of implementation plan section 6.
 *
 * <pre>
 * tegami-measure pow [--min-bits 8] [--max-bits 20] [--samples 20]
 * tegami-measure datagram --from HOST:PORT --to HOST:PORT [--sizes 4096,8192,16384]
 *                         [--count 1000] [--interval-ms 300] [--wait-s 120]
 * tegami-measure dht --i2cp HOST:PORT[,HOST:PORT...] [--nodes 8] [--items 20] [--kill 3]
 *                    [--find-timeout-s 10]
 * common: [--raw FILE.csv] (every single result) [--zero-hop] (local testing only) [--out FILE] (append the report)
 * </pre>
 */
public final class MeasureMain {
    private MeasureMain() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            usage();
        }
        Map<String, String> o = options(args);
        if (System.getProperty("i2p.dir.base") == null) {
            Path base = Files.createTempDirectory("tegami-measure-i2p");
            System.setProperty("i2p.dir.base", base.toString());
        }
        boolean zeroHop = o.containsKey("zero-hop");
        Report r = new Report();
        r.line("# I2P-Tegami measurement: " + args[0] + ", " + Instant.now());
        try (RawLog raw = RawLog.open(o.containsKey("raw") ? Path.of(o.get("raw")) : null, args[0])) {
            switch (args[0]) {
                case "pow" -> PowBenchmark.run(num(o, "min-bits", 8), num(o, "max-bits", 20), num(o, "samples", 20), r);
                case "datagram" -> {
                    List<Integer> sizes = new ArrayList<>();
                    for (String s : o.getOrDefault("sizes", "4096,8192,16384").split(",")) {
                        sizes.add(Integer.parseInt(s.strip()));
                    }
                    DatagramMeasurement.run(Sessions.config(need(o, "from"), zeroHop),
                            Sessions.config(need(o, "to"), zeroHop), sizes, num(o, "count", 1000),
                            num(o, "interval-ms", 300), num(o, "wait-s", 120) * 1000L, r, raw);
                }
                case "dht" -> {
                    List<I2cpConfig> routers = new ArrayList<>();
                    for (String s : need(o, "i2cp").split(",")) {
                        routers.add(Sessions.config(s.strip(), zeroHop));
                    }
                    DhtMeasurement.run(routers, num(o, "nodes", 8), num(o, "items", 20), num(o, "kill", 3),
                            DhtConfig.DEFAULT.withFindTimeout(Duration.ofSeconds(num(o, "find-timeout-s", 10))), r, raw);
                }
                default -> usage();
            }
        }
        System.out.println(r);
        if (o.containsKey("out")) {
            Files.writeString(Path.of(o.get("out")), r.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
        System.exit(0); // the I2P client library leaves threads behind
    }

    private static Map<String, String> options(String[] args) {
        Map<String, String> o = new HashMap<>();
        for (int i = 1; i < args.length; i++) {
            if (!args[i].startsWith("--")) {
                usage();
            }
            String k = args[i].substring(2);
            if (k.equals("zero-hop")) {
                o.put(k, "");
            } else if (i + 1 < args.length) {
                o.put(k, args[++i]);
            } else {
                usage();
            }
        }
        return o;
    }

    private static String need(Map<String, String> o, String k) {
        String v = o.get(k);
        if (v == null) {
            System.err.println("missing --" + k);
            usage();
        }
        return v;
    }

    private static int num(Map<String, String> o, String k, int def) {
        return o.containsKey(k) ? Integer.parseInt(o.get(k)) : def;
    }

    private static void usage() {
        System.err.println("usage: tegami-measure pow|datagram|dht [options]; see the class comment or docs/milestones/m5.md");
        System.exit(2);
    }
}
