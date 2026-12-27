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


package i2p.tegami.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Two engines write to each other through real routers, as the plugin does
 * (but over I2CP TCP rather than the router's internal connection). Runs only
 * when a router is given.
 *
 * <ul>
 * <li>{@code TEGAMI_I2CP} alone: both on one router with zero-hop tunnels,
 *     so no I2P network is needed.</li>
 * <li>{@code TEGAMI_I2CP} (Alice, the sender) and {@code TEGAMI_I2CP_B}
 *     (Bob): ordinary tunnels across the I2P network; the Measure workflow
 *     uses this for {@code MAX_FRAGMENTS}.</li>
 * <li>{@code TEGAMI_MAIL_KB}: size of the attachment (default 30);
 *     {@code TEGAMI_SEND_RATE}: KiB/s (default 32); {@code TEGAMI_REPORT}: a
 *     Markdown file to append the timings to; {@code TEGAMI_BUDGET_S}: the
 *     longest wait for one step, in seconds.</li>
 * </ul>
 *
 * Bob writes first, so that Alice's mail can use the private mailbox Bob
 * offered, which holds up to {@code MAX_FRAGMENTS} fragments; the public one
 * holds 16.
 *
 * <pre>TEGAMI_I2CP=127.0.0.1:7654 ./gradlew :tegami-engine:test --tests '*I2cp*'</pre>
 */
class EngineI2cpTest {
    @TempDir
    Path tmp;

    static long env(String name, long dflt) {
        String v = System.getenv(name);
        return v == null || v.isEmpty() ? dflt : Long.parseLong(v);
    }

    Engine start(String name, String i2cp, boolean zeroHop, String builtins) throws Exception {
        Path nodes = tmp.resolve(name + "-builtins.txt");
        Files.writeString(nodes, builtins);
        Map<String, String> cfg = new HashMap<>();
        cfg.put(Engine.DATA_DIR, tmp.resolve(name).toString());
        cfg.put(Engine.BUILTIN_NODES, nodes.toString());
        cfg.put(Engine.SEND_RATE, Long.toString(env("TEGAMI_SEND_RATE", 32) * 1024));
        cfg.put(Engine.I2CP, i2cp);
        if (zeroHop) {
            cfg.put(Engine.I2CP_OPTION + "inbound.length", "0");
            cfg.put(Engine.I2CP_OPTION + "outbound.length", "0");
        }
        return new Engine(cfg);
    }

    final StringBuilder report = new StringBuilder();
    long last = System.currentTimeMillis();

    void await(String what, BooleanSupplier done, long seconds) throws InterruptedException {
        long end = System.currentTimeMillis() + seconds * 1000;
        while (!done.getAsBoolean()) {
            if (System.currentTimeMillis() > end) {
                step(what, "timed out after " + seconds + " s");
                throw new AssertionError("timed out waiting for " + what);
            }
            Thread.sleep(500);
        }
        step(what, (System.currentTimeMillis() - last) / 1000 + " s");
    }

    void step(String what, String result) {
        System.out.println(what + ": " + result);
        report.append("| ").append(what).append(" | ").append(result).append(" |\n");
        last = System.currentTimeMillis();
    }

    void writeReport(String setup) throws java.io.IOException {
        String file = System.getenv("TEGAMI_REPORT");
        if (file == null || file.isEmpty()) {
            return;
        }
        String text = "\n## Mail between two plugins\n\n" + setup + "\n\n| step | time |\n| --- | --- |\n" + report;
        Files.writeString(Path.of(file), text, java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.APPEND);
    }

    static Object ok(Engine e, String method, String path, String query, Object body) {
        return EngineTest.ok(e, method, path, query, body);
    }

    static String state(Engine e) {
        return (String) EngineTest.map(EngineTest.map(EngineTest.call(e, "GET", "/status", null, null, false)[1])
                .get("node")).get("state");
    }

    @Test
    void mailThroughARouter() throws Exception {
        String i2cp = System.getenv("TEGAMI_I2CP");
        assumeTrue(i2cp != null && !i2cp.isEmpty(), "TEGAMI_I2CP not set");
        String i2cpB = System.getenv("TEGAMI_I2CP_B");
        boolean zeroHop = i2cpB == null || i2cpB.isEmpty();
        if (zeroHop) {
            i2cpB = i2cp;
        }
        long kb = env("TEGAMI_MAIL_KB", 30);
        // seconds per step; generous, it is a measurement
        long budget = Math.min(600 + kb * 2, env("TEGAMI_BUDGET_S", Long.MAX_VALUE));
        String setup = (zeroHop ? "One router, zero-hop tunnels" : "Alice on " + i2cp + ", Bob on " + i2cpB
                + ", ordinary tunnels") + "; attachment " + kb + " KiB; send rate "
                + env("TEGAMI_SEND_RATE", 32) + " KiB/s.";
        long t0 = System.currentTimeMillis();
        try (Engine a = start("a", i2cp, zeroHop, "")) {
            await("node A started", () -> "running".equals(state(a)), 600);
            String destA = Files.readString(tmp.resolve("a/node/destination.txt"));
            try (Engine b = start("b", i2cpB, zeroHop, destA)) {
                await("node B started", () -> "running".equals(state(b)), 600);
                await("nodes found each other", () -> peers(a) > 0 && peers(b) > 0, 900);
                ok(a, "POST", "/setup", null, EngineTest.body("password", "correct horse"));
                ok(b, "POST", "/setup", null, EngineTest.body("password", "battery staple"));
                await("mail clients", () -> Boolean.TRUE.equals(EngineTest.map(EngineTest.map(
                        EngineTest.call(b, "GET", "/status", null, null, false)[1]).get("mail")).get("ready")), 30);
                String alice = (String) EngineTest.map(ok(a, "POST", "/identities", null,
                        EngineTest.body("name", "Alice"))).get("address");
                String bob = (String) EngineTest.map(ok(b, "POST", "/identities", null,
                        EngineTest.body("name", "Bob"))).get("address");
                await("key bundles published", () -> published(a) && published(b), 900);

                // Bob writes first and offers Alice a private mailbox
                ok(b, "POST", "/send", null, EngineTest.body("identity", bob, "to", alice + "@tegami",
                        "subject", "hello", "text", "Write to me here", "signed", true));
                // a failing store is tried five times over about 15 minutes
                sent(b, "small mail sent (public mailbox)", 1800);
                String qa = "identity=" + alice;
                await("small mail received", () -> received(a, qa), 900);

                byte[] file = new byte[(int) (kb * 1024)];
                new SecureRandom().nextBytes(file);
                ok(a, "POST", "/send", null, EngineTest.body("identity", alice, "to", bob + "@tegami",
                        "subject", "over I2P", "text", "Hello through the router", "signed", true,
                        "attachments", List.of(EngineTest.body("name", "f.bin", "type", "application/octet-stream",
                                "data", Base64.getEncoder().encodeToString(file)))));
                Map<String, Object> rec = sent(a, "mail with " + kb + " KiB sent (private mailbox)", budget);
                Map<String, Object> to = EngineTest.list(rec.get("recipients")).get(0);
                assertEquals(true, to.get("privateMailbox"));
                step("fragments", String.valueOf(to.get("fragments")));
                String q = "identity=" + bob;
                await("mail with " + kb + " KiB received", () -> received(b, q), budget);
                Map<String, Object> s = EngineTest.list(ok(b, "GET", "/messages", q, null)).get(0);
                assertEquals(alice, s.get("signer"));
                Map<String, Object> m = EngineTest.map(ok(b, "GET", "/message", q + "&id=" + s.get("id"), null));
                assertEquals("Hello through the router", m.get("text"));
                Object[] att = EngineTest.call(b, "GET", "/attachment", q + "&id=" + s.get("id") + "&index=0", null,
                        true);
                assertArrayEquals(file, (byte[]) att[1]);
                step("total", (System.currentTimeMillis() - t0) / 1000 + " s");
            }
        } finally {
            writeReport(setup);
        }
    }

    /**
     * Waits until the newest sent mail is no longer being sent, and sends it
     * again if it failed, up to three tries; each failure goes into the report
     * with its reason. Fails the test if no try succeeds.
     */
    Map<String, Object> sent(Engine e, String what, long seconds) throws InterruptedException {
        for (int attempt = 1; ; attempt++) {
            String label = attempt == 1 ? what : what + ", try " + attempt;
            await(label, () -> !"sending".equals(newestSent(e).get("status")), seconds);
            Map<String, Object> rec = newestSent(e);
            if ("sent".equals(rec.get("status"))) {
                return rec;
            }
            step(label + ": failed", String.valueOf(rec.get("error")));
            if (attempt == 3) {
                throw new AssertionError(what + " failed three times: " + rec);
            }
            ok(e, "POST", "/sent/retry", null, EngineTest.body("id", rec.get("id")));
        }
    }

    private static Map<String, Object> newestSent(Engine e) {
        return EngineTest.list(ok(e, "GET", "/sent", null, null)).get(0);
    }

    /** Asks for new mail, waits until the check is over, and tells whether any arrived. */
    private static boolean received(Engine e, String q) {
        ok(e, "POST", "/check", null, EngineTest.body());
        try {
            do {
                Thread.sleep(2_000);
            } while (Boolean.TRUE.equals(EngineTest.map(EngineTest.map(
                    EngineTest.call(e, "GET", "/status", null, null, false)[1]).get("mail")).get("checking")));
        } catch (InterruptedException ex) {
            throw new AssertionError(ex);
        }
        return !EngineTest.list(ok(e, "GET", "/messages", q, null)).isEmpty();
    }

    private static long peers(Engine e) {
        Object p = EngineTest.map(EngineTest.map(EngineTest.call(e, "GET", "/status", null, null, false)[1])
                .get("node")).get("peers");
        return p == null ? 0 : ((Number) p).longValue();
    }

    private static boolean published(Engine e) {
        List<Map<String, Object>> ids = EngineTest.list(ok(e, "GET", "/identities", null, null));
        return !ids.isEmpty() && ((Number) ids.get(0).get("published")).longValue() > 0;
    }
}
