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

package i2p.tegami.transport.i2cp;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.reflect.Proxy;
import java.util.function.Supplier;

import net.i2p.client.I2PSession;

import org.junit.jupiter.api.Test;

/** Whether the router answered, as far as the library lets one know. */
class I2cpAskTest {
    private static I2PSession session(long millis, Supplier<int[]> limits) {
        return (I2PSession) Proxy.newProxyInstance(I2cpAskTest.class.getClassLoader(), new Class<?>[] {I2PSession.class},
                (p, m, args) -> {
                    Thread.sleep(millis);
                    return limits.get();
                });
    }

    /** The library misses an answer that comes before it begins to wait, and waits for all of the 5 seconds. */
    @Test
    void anAnswerThatTheLibraryMissedCounts() {
        int[] first = {100, 100};
        int[] second = {100, 100};
        assertSame(first, I2cpTransport.ask(session(5_000, () -> first), null));
        assertSame(second, I2cpTransport.ask(session(5_000, () -> second), first));
    }

    @Test
    void theLastAnswerIsNotANewOne() {
        int[] first = {100, 100};
        assertNull(I2cpTransport.ask(session(5_000, () -> first), first));
        assertNull(I2cpTransport.ask(session(5_000, () -> null), null));
    }
}
