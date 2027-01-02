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
import i2p.tegami.dht.Node;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.transport.RealScheduler;
import i2p.tegami.transport.Scheduler;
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
 * tegami-measure network --i2cp HOST:PORT --builtin FILE [--rounds 10] [--hops 1,2,3,4] [--dir DIR] [--csv FILE]
 * tegami-measure mail --i2cp HOST:PORT [--to HOST:PORT] --builtin FILE [--kb 0,100,1000] [--rounds 1] [--dir DIR] [--csv FILE]
 * tegami-measure report --in FILE[,FILE...]    one report from the --csv files of several runs
 * network, mail: [--leave-out NAME.b32.i2p[,...]] (nodes on the same router)
 * datagram, dht: [--raw FILE.csv] (every single result)
 * common: [--zero-hop] (local testing only) [--out FILE] (append the report)
 * </pre>
 *
 * {@code network} and {@code mail} join the network that is in use, through the
 * nodes in {@code --builtin} (docs/measuring.md); the others keep to
 * themselves.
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
        try {
            leftOut(o);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(2);
        }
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
                case "network" -> network(o, zeroHop, r);
                case "mail" -> mail(o, zeroHop, r);
                case "report" -> Samples.read(java.util.Arrays.stream(need(o, "in").split(",")).map(Path::of).toList()).report(r);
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

    private static List<Integer> numbers(Map<String, String> o, String k, String def) {
        return java.util.Arrays.stream(o.getOrDefault(k, def).split(",")).map(s -> Integer.parseInt(s.strip())).toList();
    }

    /** A node on the network in use. It sends as fast as the mail programs do, but does not relay. */
    private static Node node(String i2cp, boolean zeroHop, Path dir, Path builtin, Scheduler s) throws Exception {
        Files.createDirectories(dir);
        return new Node(dir, builtin, 0, s, Sessions.open(Sessions.config(i2cp, zeroHop), dir, "node"),
                ProtocolParams.DEFAULT, false);
    }

    /** The name made from an empty file: right in form, but no node has it. */
    static final String NAME_OF_NOTHING = "4oymiquy7qobjgx36tejs35zeqt24qpemsnzgtfeswmrw6csxbkq.b32.i2p";

    /** The names after {@code --leave-out}. */
    static List<String> leftOut(Map<String, String> o) {
        List<String> names = new ArrayList<>();
        for (String s : o.getOrDefault("leave-out", "").split(",")) {
            String name = s.strip().toLowerCase(java.util.Locale.ROOT);
            if (name.isEmpty() && !o.containsKey("leave-out")) {
                continue;
            }
            if (!name.matches("[a-z2-7]{52}\\.b32\\.i2p")) {
                throw new IllegalArgumentException("--leave-out takes names such as /status of tegami-node shows as \"destination\""
                        + " (52 letters and digits, then .b32.i2p), not \"" + s + "\"");
            }
            if (name.equals(NAME_OF_NOTHING)) {
                throw new IllegalArgumentException(name + " is what comes out when destination.txt could not be read."
                        + " Make the name again, as root");
            }
            names.add(name);
        }
        return names;
    }

    private static void checkLeftOut(List<String> names, NetworkMeasurement m) {
        for (String name : names) {
            System.err.println(m.metLeftOut().contains(name) ? "left out: " + name
                    : "NOT SEEN in the network, so nothing was left out for it: " + name + " (is the name right?)");
        }
    }

    private static Path dir(Map<String, String> o) throws Exception {
        return o.containsKey("dir") ? Files.createDirectories(Path.of(o.get("dir"))) : Files.createTempDirectory("tegami-measure");
    }

    private static Path builtin(Map<String, String> o) {
        Path p = Path.of(need(o, "builtin"));
        if (!Files.isReadable(p)) {
            System.err.println("cannot read " + p);
            System.exit(2);
        }
        return p;
    }

    /** Prints what there is when the user stops a run with Ctrl-C. */
    private static Thread whenStopped(Samples out, Runnable also) {
        Thread t = new Thread(() -> {
            Report r = new Report();
            out.report(r);
            System.out.println(r);
            also.run();
        });
        Runtime.getRuntime().addShutdownHook(t);
        return t;
    }

    private static void network(Map<String, String> o, boolean zeroHop, Report r) throws Exception {
        List<Integer> hops = numbers(o, "hops", "1,2,3,4");
        List<String> leftOut = leftOut(o);
        String i2cp = need(o, "i2cp");
        Path builtin = builtin(o);
        Samples out = new Samples(o.containsKey("csv") ? Path.of(o.get("csv")) : null);
        List<String> names;
        try (java.io.Reader in = Files.newBufferedReader(builtin)) {
            names = i2p.tegami.dht.BuiltinNodes.read(in).stream().map(d -> d.b32()).toList();
        }
        NetworkMeasurement[] running = new NetworkMeasurement[1];
        Thread stopped = whenStopped(out, () -> {
            if (running[0] != null) {
                System.err.println(running[0].nodes(names));
            }
        });
        try (Node n = node(i2cp, zeroHop, dir(o), builtin, new RealScheduler(4))) {
            NetworkMeasurement m = new NetworkMeasurement(n, Clock.REAL, out).leaveOut(leftOut);
            running[0] = m;
            if (m.join(java.util.Collections.max(hops))) {
                checkLeftOut(leftOut, m);
                int rounds = num(o, "rounds", 10);
                for (int i = 0; i < rounds; i++) {
                    m.round(hops);
                }
                System.err.println(m.nodes(names));
                checkLeftOut(leftOut, m); // once more, where it is seen: a run takes an hour
            }
        }
        Runtime.getRuntime().removeShutdownHook(stopped);
        r.heading("The network, directly and through relays");
        out.report(r);
    }

    private static void mail(Map<String, String> o, boolean zeroHop, Report r) throws Exception {
        List<String> leftOut = leftOut(o);
        String i2cp = need(o, "i2cp");
        Path builtin = builtin(o);
        Path dir = dir(o);
        Samples out = new Samples(o.containsKey("csv") ? Path.of(o.get("csv")) : null);
        Thread stopped = whenStopped(out, () -> { });
        // the stores are made anew each time; the nodes, their peers and relays stay in --dir
        Path stores = Files.createTempDirectory("tegami-measure-mail");
        Scheduler shared = new RealScheduler(4);
        try (Node a = node(i2cp, zeroHop, dir.resolve("a"), builtin, new RealScheduler(4));
                Node b = node(o.getOrDefault("to", i2cp), zeroHop, dir.resolve("b"), builtin, new RealScheduler(4));
                MailMeasurement m = new MailMeasurement(a, b, stores, shared, Clock.REAL, out)) {
            boolean joined = true;
            for (Node n : List.of(a, b)) {
                NetworkMeasurement m1 = new NetworkMeasurement(n, Clock.REAL, out).leaveOut(leftOut);
                boolean here = m1.join(n.relays().settings().sendHops());
                if (here) {
                    checkLeftOut(leftOut, m1);
                }
                joined &= here;
            }
            if (joined && m.prepare()) {
                int rounds = num(o, "rounds", 1);
                for (int i = 0; i < rounds; i++) {
                    for (int kib : numbers(o, "kb", "0,100,1000")) {
                        m.mail(kib);
                    }
                }
            }
        }
        Runtime.getRuntime().removeShutdownHook(stopped);
        r.heading("Mail from one node to another, through relays");
        out.report(r);
    }

    private static final java.util.Set<String> OPTIONS = java.util.Set.of("min-bits", "max-bits", "samples", "from", "to", "sizes",
            "count", "interval-ms", "wait-s", "i2cp", "nodes", "items", "kill", "find-timeout-s", "builtin", "rounds", "hops", "dir",
            "csv", "kb", "in", "leave-out", "raw", "zero-hop", "out");

    /** What is wrong with the options, or {@code null}: one that is ignored would only show in the results, if at all. */
    static String wrong(String[] args) {
        java.util.Set<String> had = new java.util.HashSet<>();
        for (int i = 1; i < args.length; i++) {
            String k = args[i].startsWith("--") ? args[i].substring(2) : "";
            if (!OPTIONS.contains(k)) {
                return "unknown option: " + args[i];
            }
            if (!had.add(k)) {
                return "twice: " + args[i] + " (put several values into one, with commas)";
            }
            if (!k.equals("zero-hop") && ++i == args.length) {
                return "no value after --" + k;
            }
        }
        return null;
    }

    private static Map<String, String> options(String[] args) {
        String wrong = wrong(args);
        if (wrong != null) {
            System.err.println(wrong);
            usage();
        }
        Map<String, String> o = new HashMap<>();
        for (int i = 1; i < args.length; i++) {
            String k = args[i].substring(2);
            if (k.equals("zero-hop")) {
                o.put(k, "");
            } else {
                o.put(k, args[++i]);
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
        System.err.println("usage: tegami-measure pow|datagram|dht|network|mail|report [options]; see docs/measuring.md");
        System.exit(2);
    }
}
