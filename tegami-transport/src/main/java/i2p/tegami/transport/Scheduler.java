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

package i2p.tegami.transport;

import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Time and task execution. Everything above the transport takes the time from
 * here, so the same code runs in real time ({@link RealScheduler}) and in
 * simulated time ({@link VirtualScheduler}), where a hundred days pass in
 * seconds.
 */
public interface Scheduler {

    /** The current time in Unix milliseconds. */
    long now();

    /** Runs {@code task} as soon as possible. */
    void execute(Runnable task);

    /** Runs {@code task} after {@code delayMillis}. */
    Cancellable schedule(long delayMillis, Runnable task);

    /**
     * Does long computations, such as proof of work, where they do not hold
     * up the network; the result arrives on a thread of this scheduler. By
     * default they are done at once, by the caller.
     */
    default <T> CompletableFuture<T> compute(Supplier<T> work) {
        return CompletableFuture.completedFuture(work.get());
    }

    /** A scheduled task. */
    interface Cancellable {
        /** Cancels the task if it has not run yet. */
        void cancel();
    }
}
