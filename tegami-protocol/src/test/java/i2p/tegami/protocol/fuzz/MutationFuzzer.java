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

package i2p.tegami.protocol.fuzz;

import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;

/**
 * A long-running, coverage-unaware fuzzer that needs nothing but the JVM:
 * it mutates the seeds of one target for a given time and stops at the first
 * failure. Jazzer (tools/fuzz/run-jazzer.sh) is the real fuzzer; this one is
 * for machines where Jazzer is not available.
 *
 * <pre>
 * java -cp &lt;test classpath&gt; i2p.tegami.protocol.fuzz.MutationFuzzer &lt;target&gt; &lt;seconds&gt; [seed]
 * </pre>
 */
public final class MutationFuzzer {
    private MutationFuzzer() {
    }

    public static void main(String[] args) {
        String name = args[0];
        long seconds = Long.parseLong(args[1]);
        long seed = args.length > 2 ? Long.parseLong(args[2]) : System.nanoTime();
        Map<String, Consumer<byte[]>> targets = Map.of(
                "DataPacket", FuzzSupport::dataPacket,
                "CommPacket", FuzzSupport::commPacket,
                "Fragment", FuzzSupport::fragment,
                "RelayLayer", FuzzSupport::relayLayer,
                "ReturnHop", FuzzSupport::returnHop,
                "Destination", FuzzSupport::destination);
        Consumer<byte[]> target = targets.get(name);
        if (target == null) {
            throw new IllegalArgumentException("unknown target " + name + "; one of " + targets.keySet());
        }
        List<byte[]> seeds = Seeds.all().get(name);
        Random rnd = new Random(seed);
        long end = System.currentTimeMillis() + seconds * 1000;
        long n = 0;
        while (System.currentTimeMillis() < end) {
            for (int i = 0; i < 1000; i++) {
                byte[] base = seeds.get(rnd.nextInt(seeds.size()));
                // occasionally stack mutations deeper
                byte[] input = FuzzSmokeTest.mutate(base, seeds, rnd);
                if (rnd.nextInt(8) == 0) {
                    input = FuzzSmokeTest.mutate(input, seeds, rnd);
                }
                try {
                    target.accept(input);
                } catch (RuntimeException | AssertionError | OutOfMemoryError e) {
                    System.out.println("FAILURE in " + name + " after " + n + " inputs (seed " + seed + ")");
                    System.out.println("input: " + i2p.tegami.crypto.Bytes.toHex(input));
                    e.printStackTrace(System.out);
                    System.exit(1);
                }
                n++;
            }
        }
        System.out.println(name + ": " + n + " inputs in " + seconds + " s, no failure (seed " + seed + ")");
    }
}
