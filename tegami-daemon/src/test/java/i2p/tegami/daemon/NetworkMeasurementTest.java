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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.dht.Node;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.transport.VirtualScheduler;
import i2p.tegami.transport.sim.NetworkConditions;
import i2p.tegami.transport.sim.SimNetwork;

/** The measurements of the network in use, on a simulated one. */
class NetworkMeasurementTest {
    @TempDir
    Path tmp;
    private final VirtualScheduler s = new VirtualScheduler(1_797_400_000_000L);
    private final SimNetwork net = new SimNetwork(s, new NetworkConditions(500, 3000, 0.01), 3);
    private final List<Node> nodes = new ArrayList<>();
    private final Clock clock = new Clock() {
        @Override
        public long now() {
            return s.now();
        }

        @Override
        public boolean until(BooleanSupplier done, long millis) {
            return s.runUntil(done, millis);
        }
    };

    private Node node(String name, boolean relaying) throws Exception {
        Node n = new Node(tmp.resolve(name), tmp.resolve("builtin-nodes.txt"), 0, s, net.addNode(), ProtocolParams.DEFAULT,
                relaying);
        nodes.add(n);
        return n;
    }

    private void network() throws Exception {
        Node first = node("n0", true);
        Files.copy(tmp.resolve("n0/destination.txt"), tmp.resolve("builtin-nodes.txt"));
        first.run();
        for (int i = 1; i < 8; i++) {
            node("n" + i, true).run();
        }
        s.advance(300_000);
    }

    private static void close(List<Node> nodes) {
        nodes.forEach(Node::close);
    }

    @Test
    void everyStepIsMeasured() throws Exception {
        network();
        Node mine = node("mine", false);
        Path csv = tmp.resolve("m.csv");
        Samples out = new Samples(csv);
        NetworkMeasurement m = new NetworkMeasurement(mine, clock, out);
        assertTrue(m.join(3));
        assertFalse(mine.dht().relaying());
        m.round(List.of(1, 3));
        m.round(List.of(1, 3));
        for (String what : List.of("lookup", "store", "fetch")) {
            assertEquals(2, out.of(what, "direct").size(), what);
        }
        for (int hops : new int[] {1, 3}) {
            for (String what : List.of("relay-taken", "relay-store", "relay-fetch")) {
                assertEquals(2, out.of(what, hops).size(), what);
            }
            assertTrue(out.of("relay-store", hops).stream().anyMatch(Samples.Sample::ok), "some arrive");
            assertTrue(out.of("relay-fetch", hops).stream().anyMatch(Samples.Sample::ok), "some come back");
        }
        assertEquals(2, out.of("mail-store", 2).size());
        assertEquals(2, out.of("mail-index", 2).size());
        assertEquals(8, out.of("#peers", "").get(1).value());
        s.advance(60_000);
        int left = nodes.stream().mapToInt(n -> n.dht().storage().counts()[0]).sum();
        assertTrue(left < 15, "8 packets on 9 nodes were deleted again, but for lost datagrams; left: " + left);

        // the file has all of it, and nothing that says who took part
        String text = Files.readString(csv);
        for (Node n : nodes) {
            assertFalse(text.contains(n.destination().b32().substring(0, 20)));
        }
        Report direct = new Report();
        out.report(direct);
        Report read = new Report();
        Samples.read(List.of(csv)).report(read);
        assertEquals(direct.toString(), read.toString());
        assertTrue(read.toString().contains("| relay-store | 3 | 2 |"), read.toString());
        close(nodes);
    }

    /** As a node on the same router, which is a built-in one besides. */
    @Test
    void aNodeThatIsLeftOutIsNotAsked() throws Exception {
        network();
        Node near = nodes.get(0);
        Node learnt = nodes.get(5); // no built-in one: others tell of it
        Files.writeString(tmp.resolve("builtin-nodes.txt"), Files.readString(tmp.resolve("n0/destination.txt"))
                + Files.readString(tmp.resolve("n1/destination.txt")));
        Node mine = node("mine", false);
        List<String> asked = new ArrayList<>();
        for (Node n : List.of(near, learnt)) {
            n.messenger().setRequestHandler((from, r) -> {
                if (from.equals(mine.destination())) {
                    asked.add(r.toString());
                }
                return null; // nor would it answer
            });
        }
        mine.dht().routingTable().seen(learnt.destination(), s.now()); // it spoke first
        String nobody = "b".repeat(52) + ".b32.i2p";
        Samples out = new Samples(null);
        NetworkMeasurement m = new NetworkMeasurement(mine, clock, out).leaveOut(
                List.of(near.destination().b32(), learnt.destination().b32(), nobody));
        assertEquals(0, mine.dht().routingTable().size());
        assertTrue(m.join(2));
        m.round(List.of(1, 2));
        assertEquals(List.of(), asked);
        assertEquals(Set.of(near.destination().b32(), learnt.destination().b32()), m.metLeftOut());
        assertEquals(Set.of(), m.near(), "all others are seconds away");
        assertEquals(6, out.of("#peers", "").get(0).value());
        String table = m.nodes(List.of(near.destination().b32(), nodes.get(1).destination().b32()));
        assertEquals(1 + 6, table.strip().split("\n").length, table);
        assertTrue(table.contains("built-in 2") && !table.contains("built-in 1"), table);
        for (String what : List.of("store", "fetch", "lookup")) {
            assertTrue(out.of(what, "direct").get(0).ok(), what);
        }
        close(nodes);
    }

    @Test
    void namesToLeaveOut() {
        String name = "a".repeat(52) + ".b32.i2p";
        assertEquals(List.of(), MeasureMain.leftOut(Map.of()));
        assertEquals(List.of(name, name), MeasureMain.leftOut(Map.of("leave-out", name + ", " + name.toUpperCase(Locale.ROOT))));
        for (String bad : List.of("", "tegami.i2p", "a".repeat(51) + ".b32.i2p", MeasureMain.NAME_OF_NOTHING)) {
            assertThrows(IllegalArgumentException.class, () -> MeasureMain.leftOut(Map.of("leave-out", bad)), bad);
        }
    }

    @Test
    void noOptionIsIgnored() {
        assertEquals(null, MeasureMain.wrong("network --i2cp h:1 --zero-hop --builtin f --leave-out a,b".split(" ")));
        for (String bad : List.of("network --leaveout a", "network --leave-out a --leave-out b", "network --leave-out a b",
                "network --leave-out")) {
            assertTrue(MeasureMain.wrong(bad.split(" ")) != null, bad);
        }
    }

    @Test
    void theNameOfNothing() throws Exception {
        byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest();
        StringBuilder b = new StringBuilder();
        for (char c : new java.math.BigInteger(1, h).shiftLeft(4).toString(32).toCharArray()) {
            b.append("abcdefghijklmnopqrstuvwxyz234567".charAt(Character.digit(c, 32)));
        }
        assertEquals(MeasureMain.NAME_OF_NOTHING, b + ".b32.i2p");
    }

    @Test
    void aNodeOnTheSameRouterIsNoticed() throws Exception {
        NetworkMeasurement m = new NetworkMeasurement(node("mine", false), clock, new Samples(null));
        m.answered("far", 700);
        m.answered("near", 3);
        m.answered("near", 2);
        assertEquals(Set.of("near"), m.near());
        close(nodes);
    }

    @Test
    void mailIsMeasured() throws Exception {
        network();
        Samples out = new Samples(null);
        Node a = node("a", false);
        Node b = node("b", false);
        for (Node n : List.of(a, b)) {
            assertTrue(new NetworkMeasurement(n, clock, out).join(2));
        }
        try (MailMeasurement m = new MailMeasurement(a, b, tmp.resolve("stores"), s, clock, out)) {
            assertTrue(m.prepare());
            assertTrue(m.mail(0));
            assertTrue(m.mail(60));
        }
        assertEquals(1, out.of("mail-received", 60).size());
        assertTrue(out.of("mail-sent", 60).get(0).ok());
        assertTrue(out.of("#fragments", 60).get(0).value() >= 9, "" + out.of("#fragments", 60));
        close(nodes);
    }

    @Test
    void ratesHaveARange() {
        assertEquals("-", Samples.range(0, 0));
        assertEquals("72 to 100 %", Samples.range(10, 10));
        assertEquals("40 to 60 %", Samples.range(48, 96));
        assertEquals(new Samples.Sample(Instant.parse("2027-01-02T03:04:05Z"), "store", "2", false, 7),
                Samples.Sample.parse("2027-01-02T03:04:05Z,store,2,0,7"));
    }
}
