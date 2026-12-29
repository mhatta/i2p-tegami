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

package i2p.tegami.echo;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * How many answers may still go out. Kept in memory only, and the addresses
 * only as hashes under a key that no other start of the program knows.
 */
final class Limits {
    private static final long HOUR = 3_600_000;
    private static final long DAY = 24 * HOUR;

    private final int perAddress;
    private final int perHour;
    private final SecretKeySpec key;
    private final Map<String, Deque<Long>> byAddress = new HashMap<>();
    private final Deque<Long> all = new ArrayDeque<>();

    Limits(int perAddress, int perHour, SecureRandom random) {
        this.perAddress = perAddress;
        this.perHour = perHour;
        byte[] k = new byte[32];
        random.nextBytes(k);
        this.key = new SecretKeySpec(k, "HmacSHA256");
    }

    /** Counts an answer to {@code address}; false, and nothing counted, if that would be too many. */
    boolean take(String address, long now) {
        forget(all, now - HOUR);
        byAddress.values().removeIf(times -> {
            forget(times, now - DAY);
            return times.isEmpty();
        });
        Deque<Long> its = byAddress.computeIfAbsent(hash(address), a -> new ArrayDeque<>());
        if (its.size() >= perAddress || all.size() >= perHour) {
            return false;
        }
        its.add(now);
        all.add(now);
        return true;
    }

    private static void forget(Deque<Long> times, long before) {
        while (!times.isEmpty() && times.peek() <= before) {
            times.remove();
        }
    }

    private String hash(String address) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(key);
            return Base64.getEncoder().encodeToString(m.doFinal(address.getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e); // every Java has it
        }
    }
}
