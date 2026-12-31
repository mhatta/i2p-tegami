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

package i2p.tegami.dht;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.protocol.I2PDestination;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.transport.VirtualScheduler;
import i2p.tegami.transport.sim.NetworkConditions;
import i2p.tegami.transport.sim.SimNetwork;

class NodeTest {
    @TempDir
    Path tmp;

    private Node node(String name, VirtualScheduler s, SimNetwork net) throws IOException {
        return new Node(tmp.resolve(name), tmp.resolve("builtin-nodes.txt"), 0, s, net.addNode(),
                ProtocolParams.DEFAULT);
    }

    @Test
    void nodesJoinSaveTheirPeersAndRejoinFromThem() throws Exception {
        VirtualScheduler s = new VirtualScheduler(1_797_400_000_000L);
        SimNetwork net = new SimNetwork(s, NetworkConditions.PERFECT, 1);
        Node n1 = node("n1", s, net);
        n1.run();
        String dest1 = Files.readString(tmp.resolve("n1").resolve("destination.txt")).strip();
        assertEquals(n1.destination(), BuiltinNodes.decode(dest1));

        Path nodes = tmp.resolve("builtin-nodes.txt");
        Files.writeString(nodes, "# test network\n" + dest1 + "\n");
        Node n2 = node("n2", s, net);
        n2.run();
        s.advance(60_000);
        assertTrue(n2.dht().routingTable().contains(n1.destination()));
        assertEquals(1, n2.dht().routingTable().size());

        s.advance(Node.SAVE_PEERS_MS);
        List<I2PDestination> saved = BuiltinNodes.read(new StringReader(
                Files.readString(tmp.resolve("n2").resolve("peers.txt"), StandardCharsets.US_ASCII)));
        assertEquals(List.of(n1.destination()), saved);
        Files.delete(nodes);
        assertEquals(List.of(n1.destination()), n2.seeds(), "the saved peers are enough to rejoin");
        n2.close();
        n1.close();
    }

    /** When nobody answers for a while, those who did before are still the ones to ask. */
    @Test
    void theSavedPeersOutlastALongSilence() throws Exception {
        VirtualScheduler s = new VirtualScheduler(1_797_400_000_000L);
        SimNetwork net = new SimNetwork(s, NetworkConditions.PERFECT, 4);
        Node n1 = node("n1", s, net);
        n1.run();
        Path nodes = tmp.resolve("builtin-nodes.txt");
        Files.writeString(nodes, BuiltinNodes.encode(n1.destination()) + "\n");
        Node n2 = node("n2", s, net);
        n2.run();
        s.advance(Node.SAVE_PEERS_MS + 60_000);
        Files.writeString(nodes, "# none\n");
        assertEquals(List.of(n1.destination()), n2.seeds());

        net.cut(n1.destination(), n2.destination());
        s.advance(6 * 3_600_000L);
        assertEquals(List.of(), n2.dht().routingTable().reachable(10, s.now()), "it does not answer");
        n2.close();
        assertEquals(List.of(n1.destination()), BuiltinNodes.read(new StringReader(
                Files.readString(tmp.resolve("n2").resolve("peers.txt"), StandardCharsets.US_ASCII))));
        n1.close();
    }

    /** A first join that fails (here: the link is down) is tried again while the node has no peers. */
    @Test
    void joinIsRetriedWhileAlone() throws Exception {
        VirtualScheduler s = new VirtualScheduler(1_797_400_000_000L);
        SimNetwork net = new SimNetwork(s, NetworkConditions.PERFECT, 2);
        Node n1 = node("n1", s, net);
        n1.run();
        Files.writeString(tmp.resolve("builtin-nodes.txt"), BuiltinNodes.encode(n1.destination()) + "\n");
        Node n2 = node("n2", s, net);
        net.cut(n1.destination(), n2.destination());
        n2.run();
        s.advance(Node.REJOIN_MS - 1000);
        assertEquals(0, n2.dht().routingTable().size(), "the first join failed");
        net.heal(n1.destination(), n2.destination());
        s.advance(Node.REJOIN_MS);
        assertTrue(n2.dht().routingTable().contains(n1.destination()), "joined on a later try");
        n2.close();
        n1.close();
    }

    /** Relays are asked for their records one by one; a node that starts again must not be without them until then. */
    @Test
    void relaysAreKnownAgainAfterARestart() throws Exception {
        VirtualScheduler s = new VirtualScheduler(1_797_400_000_000L);
        SimNetwork net = new SimNetwork(s, NetworkConditions.PERFECT, 3);
        List<Node> others = new java.util.ArrayList<>();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            Node n = node("o" + i, s, net);
            n.run();
            others.add(n);
            b.append(BuiltinNodes.encode(n.destination())).append('\n');
            Files.writeString(tmp.resolve("builtin-nodes.txt"), b);
        }
        SimNetwork.SimTransport mine = net.addNode();
        Node a = new Node(tmp.resolve("a"), tmp.resolve("builtin-nodes.txt"), 0, s, mine, ProtocolParams.DEFAULT);
        assertEquals(0, a.relays().known());
        a.run();
        s.advance(5_000);
        assertEquals(4, a.relays().known(), "right after joining");
        List<BuiltinNodes.Entry> line = BuiltinNodes.entries(new StringReader(
                Files.readString(tmp.resolve("o0").resolve("builtin-line.txt"))));
        assertEquals(others.get(0).destination(), line.get(0).destination());
        assertEquals(others.get(0).dht().relayService().keys().signingKeyHash(), line.get(0).key());
        // not closed: Android ends a process without a word

        Path file = tmp.resolve("a").resolve("relays.dat");
        assertTrue(Files.exists(file));
        Files.delete(tmp.resolve("builtin-nodes.txt"));
        others.forEach(o -> o.dht().enableRelaying(null)); // nobody gives a record now
        Node again = new Node(tmp.resolve("a"), tmp.resolve("builtin-nodes.txt"), 0, s, mine, ProtocolParams.DEFAULT);
        assertEquals(4, again.seeds().size(), "they are nodes to join through, too");
        again.run();
        s.advance(5_000);
        assertEquals(4, again.relays().known());

        Files.write(file, new byte[] {'T', 'G', 'r', 'r', 1, 0, 9, 1});
        Node damaged = new Node(tmp.resolve("a"), tmp.resolve("builtin-nodes.txt"), 0, s, mine, ProtocolParams.DEFAULT);
        assertEquals(0, damaged.relays().known());
        damaged.close();
        again.close();
        a.close();
        others.forEach(Node::close);
    }
}
