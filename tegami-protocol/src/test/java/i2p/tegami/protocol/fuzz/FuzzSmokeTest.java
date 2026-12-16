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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

/**
 * Runs every fuzz target on its seeds and on a few thousand mutations of them,
 * so that each build exercises the decoders on malformed input. Coverage-guided
 * fuzzing with Jazzer runs separately (tools/fuzz/run-jazzer.sh).
 */
class FuzzSmokeTest {
    private static final int MUTATIONS_PER_SEED = 400;

    private static final Map<String, Consumer<byte[]>> TARGETS = Map.of(
            "DataPacket", FuzzSupport::dataPacket,
            "CommPacket", FuzzSupport::commPacket,
            "Fragment", FuzzSupport::fragment,
            "RelayLayer", FuzzSupport::relayLayer,
            "ReturnHop", FuzzSupport::returnHop,
            "Destination", FuzzSupport::destination);

    @Test
    void mutatedSeedsNeverCrash() {
        Random rnd = new Random(20261217);
        for (Map.Entry<String, List<byte[]>> e : Seeds.all().entrySet()) {
            Consumer<byte[]> target = TARGETS.get(e.getKey());
            List<byte[]> seeds = e.getValue();
            for (byte[] seed : seeds) {
                run(target, seed, e.getKey());
                for (int i = 0; i < MUTATIONS_PER_SEED; i++) {
                    run(target, mutate(seed, seeds, rnd), e.getKey());
                }
            }
            for (int len : new int[] {0, 1, 2, 37, 38, 39, 448, 6600, 8192}) {
                run(target, new byte[len], e.getKey());
                byte[] r = new byte[len];
                rnd.nextBytes(r);
                run(target, r, e.getKey());
            }
        }
    }

    private static void run(Consumer<byte[]> target, byte[] input, String name) {
        try {
            target.accept(input);
        } catch (RuntimeException | AssertionError | OutOfMemoryError e) {
            throw new AssertionError(name + " failed on input of " + input.length + " bytes: "
                    + i2p.tegami.crypto.Bytes.toHex(java.util.Arrays.copyOf(input, Math.min(input.length, 64))), e);
        }
    }

    /** A cheap structure-unaware mutator: bit flips, interesting bytes, truncation, extension, splicing. */
    static byte[] mutate(byte[] seed, List<byte[]> pool, Random rnd) {
        byte[] b = seed.clone();
        int ops = 1 + rnd.nextInt(4);
        for (int k = 0; k < ops; k++) {
            if (b.length == 0) {
                b = new byte[1 + rnd.nextInt(8)];
            }
            switch (rnd.nextInt(7)) {
                case 0 -> b[rnd.nextInt(b.length)] ^= (byte) (1 << rnd.nextInt(8));
                case 1 -> b[rnd.nextInt(b.length)] = (byte) new int[] {0, 0xFF, 0x7F, 0x80, 1}[rnd.nextInt(5)];
                case 2 -> b = java.util.Arrays.copyOf(b, rnd.nextInt(b.length + 1));
                case 3 -> b = java.util.Arrays.copyOf(b, b.length + 1 + rnd.nextInt(16));
                case 4 -> {
                    // overwrite a 2- or 4-byte window (length fields) with an extreme value
                    int w = rnd.nextBoolean() ? 2 : 4;
                    if (b.length >= w) {
                        int off = rnd.nextInt(b.length - w + 1);
                        byte v = rnd.nextBoolean() ? (byte) 0xFF : 0;
                        for (int i = 0; i < w; i++) {
                            b[off + i] = v;
                        }
                        if (rnd.nextBoolean()) {
                            b[off + w - 1] = (byte) rnd.nextInt(256);
                        }
                    }
                }
                case 5 -> {
                    byte[] other = pool.get(rnd.nextInt(pool.size()));
                    int cut = rnd.nextInt(b.length + 1);
                    int from = rnd.nextInt(other.length + 1);
                    List<Byte> out = new ArrayList<>();
                    for (int i = 0; i < cut; i++) {
                        out.add(b[i]);
                    }
                    for (int i = from; i < other.length && out.size() < 40_000; i++) {
                        out.add(other[i]);
                    }
                    b = new byte[out.size()];
                    for (int i = 0; i < b.length; i++) {
                        b[i] = out.get(i);
                    }
                }
                default -> {
                    int off = rnd.nextInt(b.length);
                    int len = Math.min(b.length - off, 1 + rnd.nextInt(64));
                    byte[] junk = new byte[len];
                    rnd.nextBytes(junk);
                    System.arraycopy(junk, 0, b, off, len);
                }
            }
        }
        return b;
    }
}
