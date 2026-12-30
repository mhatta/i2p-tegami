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

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/** Time and waiting, so that a measurement also runs on the simulated network, in a test. */
interface Clock {
    long now();

    /** Waits until {@code done}, for at most {@code millis}; whether it was. */
    boolean until(BooleanSupplier done, long millis) throws InterruptedException;

    /** The result of {@code f}, or {@code null} if it failed or took too long. */
    default <T> T await(CompletableFuture<T> f, long millis) throws InterruptedException {
        return until(f::isDone, millis) && !f.isCompletedExceptionally() ? f.join() : null;
    }

    Clock REAL = new Clock() {
        @Override
        public long now() {
            return System.currentTimeMillis();
        }

        @Override
        public boolean until(BooleanSupplier done, long millis) throws InterruptedException {
            long end = System.nanoTime() + millis * 1_000_000;
            while (!done.getAsBoolean()) {
                if (System.nanoTime() > end) {
                    return false;
                }
                Thread.sleep(50);
            }
            return true;
        }

        @Override
        public <T> T await(CompletableFuture<T> f, long millis) throws InterruptedException {
            try {
                return f.get(millis, TimeUnit.MILLISECONDS);
            } catch (ExecutionException | TimeoutException e) {
                return null;
            }
        }
    };
}
