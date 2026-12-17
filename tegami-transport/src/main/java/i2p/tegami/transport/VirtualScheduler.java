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

import java.util.PriorityQueue;
import java.util.function.BooleanSupplier;

/**
 * Simulated time. Nothing happens until {@link #advance} or {@link #runUntil}
 * is called; tasks then run in time order on the calling thread, so a
 * simulation with a fixed random seed is fully reproducible.
 * <p>
 * Not thread-safe: use it from one thread only.
 */
public final class VirtualScheduler implements Scheduler {
    private final PriorityQueue<Task> queue = new PriorityQueue<>();
    private long now;
    private long seq;

    private static final class Task implements Comparable<Task>, Cancellable {
        final long time;
        final long order;
        final Runnable action;
        boolean cancelled;

        Task(long time, long order, Runnable action) {
            this.time = time;
            this.order = order;
            this.action = action;
        }

        @Override
        public int compareTo(Task o) {
            return time != o.time ? Long.compare(time, o.time) : Long.compare(order, o.order);
        }

        @Override
        public void cancel() {
            cancelled = true;
        }
    }

    /** Starts the clock at {@code startMillis}. */
    public VirtualScheduler(long startMillis) {
        this.now = startMillis;
    }

    @Override
    public long now() {
        return now;
    }

    @Override
    public void execute(Runnable task) {
        schedule(0, task);
    }

    @Override
    public Cancellable schedule(long delayMillis, Runnable task) {
        Task t = new Task(now + Math.max(0, delayMillis), seq++, task);
        queue.add(t);
        return t;
    }

    /** Runs every task due within the next {@code millis}, then sets the clock to that time. */
    public void advance(long millis) {
        long end = now + millis;
        while (!queue.isEmpty() && queue.peek().time <= end) {
            runNext();
        }
        now = end;
    }

    /**
     * Runs tasks in order until {@code done} is true or nothing is left, but
     * never past {@code maxMillis} from now.
     *
     * @return whether {@code done} became true
     */
    public boolean runUntil(BooleanSupplier done, long maxMillis) {
        long end = now + maxMillis;
        while (!done.getAsBoolean()) {
            if (queue.isEmpty() || queue.peek().time > end) {
                return done.getAsBoolean();
            }
            runNext();
        }
        return true;
    }

    /** Runs everything queued, including tasks those tasks schedule, up to {@code maxMillis} ahead. */
    public void runAll(long maxMillis) {
        runUntil(() -> false, maxMillis);
    }

    /** Tasks still waiting. */
    public int pending() {
        return (int) queue.stream().filter(t -> !t.cancelled).count();
    }

    private void runNext() {
        Task t = queue.poll();
        now = Math.max(now, t.time);
        if (!t.cancelled) {
            t.action.run();
        }
    }
}
