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

package i2p.tegami.core;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import i2p.tegami.transport.Futures;

/**
 * How many fragments are under way at a time, for all mail together. More at
 * a time is faster, until the tunnels are full: then the router drops what
 * does not fit, and all of it has to be sent again. So two successes allow one
 * more, and each failure takes 30 % away. {@link #MOST} is kept up while no
 * more than one try in fifteen fails; if one in seven does, about nine are left.
 *
 * <p>Mails take turns, one fragment each, so that a short one does not wait
 * for a long one. What has to be sent again takes a lane like anything else:
 * when the connection was gone for a while, all of it is due at the same time.
 */
final class Lanes {
    static final int FIRST = 8;
    static final int LEAST = 4;
    static final int MOST = 24;

    /** The tasks of one call of {@link #run}. */
    private static final class Job {
        final CompletableFuture<Void> done = new CompletableFuture<>();
        /** Neither started nor given up. */
        int waiting;
        int running;
        Throwable failure;

        boolean over() {
            return running == 0 && waiting == 0;
        }
    }

    private record Task(Job job, Supplier<CompletableFuture<Void>> start) {
    }

    /** What waits of one mail, or of one page of a mailbox. A task is forgotten once it was started. */
    private record Queue(Object owner, ArrayDeque<Task> tasks) {
    }

    /** Those that have something waiting, in the order of their turns. */
    private final ArrayDeque<Queue> queues = new ArrayDeque<>();
    private double width = FIRST;
    private int running;
    private boolean starting;

    /** Something got through: a store was confirmed, or a packet fetched. */
    synchronized void succeeded() {
        width = Math.min(MOST, width + 0.5);
    }

    /** A try was in vain. */
    synchronized void failed() {
        width = Math.max(LEAST, width * 0.7);
    }

    synchronized int width() {
        return (int) width;
    }

    /**
     * Starts {@code tasks} in order, as lanes become free; a lane is free
     * again when the future of its task is done.
     *
     * @param owner the mail or page they belong to; those of one owner share its turns, and what is added later goes first
     * @return done when all of them are; if one fails, no more are started, and
     *     it fails once those under way are done
     */
    CompletableFuture<Void> run(Object owner, List<Supplier<CompletableFuture<Void>>> tasks) {
        Job j = new Job();
        if (tasks.isEmpty()) {
            j.done.complete(null);
            return j.done;
        }
        synchronized (this) {
            j.waiting = tasks.size();
            Queue q = null;
            for (Queue there : queues) {
                if (there.owner() == owner) {
                    q = there;
                }
            }
            if (q == null) {
                q = new Queue(owner, new ArrayDeque<>());
                queues.add(q);
            }
            for (int i = tasks.size() - 1; i >= 0; i--) {
                q.tasks().addFirst(new Task(j, tasks.get(i)));
            }
        }
        start();
        return j.done;
    }

    private void start() {
        while (true) {
            Task task;
            synchronized (this) {
                if (starting) {
                    return; // a task that was done at once, or another thread: the loop below goes on
                }
                if (running >= (int) width || queues.isEmpty()) {
                    return;
                }
                Queue q = queues.poll();
                task = q.tasks().poll();
                if (!q.tasks().isEmpty()) {
                    queues.add(q);
                }
                task.job().waiting--;
                task.job().running++;
                running++;
                starting = true;
            }
            CompletableFuture<Void> f;
            try {
                f = task.start().get();
            } catch (RuntimeException | Error e) {
                f = Futures.failed(e); // whatever it is, the others must go on
            }
            Job j = task.job();
            f.whenComplete((v, e) -> ended(j, e));
            synchronized (this) {
                starting = false;
            }
        }
    }

    private void ended(Job j, Throwable e) {
        boolean over;
        synchronized (this) {
            running--;
            j.running--;
            if (e != null && j.failure == null) {
                j.failure = e;
                j.waiting = 0;
                queues.forEach(q -> q.tasks().removeIf(t -> t.job() == j));
                queues.removeIf(q -> q.tasks().isEmpty());
            }
            over = j.over();
        }
        if (over) {
            if (j.failure == null) {
                j.done.complete(null);
            } else {
                j.done.completeExceptionally(j.failure);
            }
        }
        start();
    }
}
