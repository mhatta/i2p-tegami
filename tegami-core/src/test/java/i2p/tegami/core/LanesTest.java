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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

class LanesTest {
    final Lanes lanes = new Lanes();
    /** What was started, in order: the name of the mail and the number of the fragment. */
    final List<String> started = new ArrayList<>();
    final List<CompletableFuture<Void>> running = new ArrayList<>();

    private List<Supplier<CompletableFuture<Void>>> mail(String name, int n) {
        List<Supplier<CompletableFuture<Void>>> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String s = name + i;
            out.add(() -> {
                started.add(s);
                CompletableFuture<Void> f = new CompletableFuture<>();
                running.add(f);
                return f;
            });
        }
        return out;
    }

    @Test
    void moreWhileItGoesWellAndFewerWhenItDoesNot() {
        CompletableFuture<Void> done = lanes.run(new Object(), mail("a", 100));
        assertEquals(Lanes.FIRST, started.size());
        for (int i = 0; i < 50; i++) {
            lanes.succeeded();
            running.remove(0).complete(null);
        }
        assertEquals(Lanes.MOST, lanes.width());
        assertEquals(Lanes.MOST, running.size());
        lanes.failed();
        assertEquals(16, lanes.width());
        for (int i = 0; i < 20; i++) {
            lanes.failed();
        }
        assertEquals(Lanes.LEAST, lanes.width());
        while (!running.isEmpty()) {
            assertFalse(done.isDone());
            running.remove(0).complete(null);
        }
        assertTrue(done.isDone());
        assertEquals(100, started.size());
        assertEquals("a99", started.get(99));
    }

    @Test
    void aShortMailDoesNotWaitForALongOne() {
        lanes.run(new Object(), mail("long", 1000));
        CompletableFuture<Void> small = lanes.run(new Object(), mail("small", 2));
        for (int i = 0; i < Lanes.FIRST; i++) {
            running.remove(0).complete(null);
        }
        assertTrue(started.containsAll(List.of("small0", "small1")));
        List.copyOf(running).forEach(f -> f.complete(null));
        assertTrue(small.isDone());
    }

    @Test
    void afterAFailureNothingMoreIsStarted() {
        CompletableFuture<Void> done = lanes.run(new Object(), mail("a", 50));
        running.get(3).completeExceptionally(new IllegalStateException("no"));
        assertFalse(done.isDone(), "others are under way");
        int n = started.size();
        List.copyOf(running).forEach(f -> f.complete(null));
        assertTrue(done.isCompletedExceptionally());
        assertEquals(n, started.size());
        assertTrue(lanes.run(this, List.of()).isDone());
        lanes.run(new Object(), mail("b", 1));
        assertEquals(n + 1, started.size(), "the lanes are free again");
    }

    /** On a network without delays, and with many fragments: no call for each. */
    @Test
    void whatIsDoneAtOnceNeedsNoStack() {
        List<Supplier<CompletableFuture<Void>>> many = new ArrayList<>();
        for (int i = 0; i < 200_000; i++) {
            many.add(() -> CompletableFuture.completedFuture(null));
        }
        assertTrue(lanes.run(this, many).isDone());
    }

    /** What is sent again takes a lane too, before the rest of its mail and not at the expense of others. */
    @Test
    void whatIsAddedLaterSharesTheTurnsOfItsMail() {
        lanes.run("long", mail("long", 100));
        for (int i = 0; i < 20; i++) {
            lanes.run("long", mail("again" + i + "-", 1));
        }
        lanes.run("small", mail("small", 3));
        assertEquals(Lanes.FIRST, started.size());
        for (int i = 0; i < 6; i++) {
            running.remove(0).complete(null);
        }
        assertEquals(List.of("again19-0", "small0", "again18-0", "small1", "again17-0", "small2"),
                started.subList(Lanes.FIRST, started.size()));
    }

    @Test
    void anErrorDoesNotBlockTheLanes() {
        CompletableFuture<Void> bad = lanes.run("a", List.of(() -> {
            throw new StackOverflowError();
        }));
        assertTrue(bad.isCompletedExceptionally());
        lanes.run("b", mail("b", 1));
        assertEquals(List.of("b0"), started);
    }
}
