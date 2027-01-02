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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.dht.BuiltinNodes;
import i2p.tegami.protocol.ProtocolParams;
import i2p.tegami.transport.VirtualScheduler;
import i2p.tegami.transport.sim.NetworkConditions;
import i2p.tegami.transport.sim.SimNetwork;

class NodeDaemonTest {
    @TempDir
    Path tmp;

    static NodeConfig config(String text, Path base) throws IOException {
        Properties p = new Properties();
        p.load(new StringReader(text));
        return NodeConfig.parse(p, base);
    }

    @Test
    void configurationFile() throws Exception {
        // an absolute path on this system: /var/lib/x, or C:\var\lib\x on Windows
        // (written with "/", since a properties file takes "\" as an escape)
        Path absolute = tmp.getRoot().resolve("var").resolve("lib").resolve("x");
        NodeConfig c = config("i2cp = 10.0.0.5:27654\ni2cp.option.inbound.length = 2\n"
                + "data.dir = " + absolute.toString().replace('\\', '/') + "\n"
                + "builtin.nodes = nodes.txt\nadmin.port = 0\nsend.rate = 16\n", tmp);
        assertEquals("10.0.0.5", c.i2cp().host());
        assertEquals(27654, c.i2cp().port());
        assertEquals(Map.of("inbound.length", "2", "inbound.nickname", "Tegami-node", "outbound.nickname", "Tegami-node"),
                c.i2cp().options());
        assertEquals(absolute, c.dataDir(), "an absolute path stays as it is");
        assertEquals(tmp.resolve("nodes.txt"), c.builtinNodes(), "relative to the file");
        assertEquals(0, c.adminPort());
        assertEquals(16, c.sendRateKiB());
        NodeConfig d = config("", tmp);
        assertEquals(0, d.sendRateKiB(), "no limit by default");
        assertEquals(7654, d.i2cp().port());
        assertEquals(7673, d.adminPort(), "not 7660, Java I2P's POP3 proxy");
        assertEquals("Tegami-node", d.i2cp().options().get("inbound.nickname"), "apart from the plugin's tunnels");
        assertEquals(tmp.resolve("data"), d.dataDir());
        assertThrows(IOException.class, () -> config("i2cp = nonsense\n", tmp));
        assertThrows(IOException.class, () -> config("admin.port = 70000\n", tmp));
        assertThrows(IOException.class, () -> config("send.rate = -1\n", tmp));
    }

    /** The node itself is tested in tegami-dht (NodeTest); here, that the configuration reaches it. */
    @Test
    void runsANodeAndReportsIt() throws Exception {
        VirtualScheduler s = new VirtualScheduler(1_797_400_000_000L);
        SimNetwork net = new SimNetwork(s, NetworkConditions.PERFECT, 1);
        NodeConfig c1 = config("admin.port = 0\ndata.dir = n1\n", tmp);
        NodeDaemon n1 = new NodeDaemon(c1, s, net.addNode(), ProtocolParams.DEFAULT);
        n1.run();
        String dest1 = Files.readString(c1.dataDir().resolve("destination.txt")).strip();
        assertEquals(n1.destination(), BuiltinNodes.decode(dest1));
        Files.writeString(tmp.resolve("builtin-nodes.txt"), dest1 + "\n");
        NodeDaemon n2 = new NodeDaemon(config("admin.port = 0\ndata.dir = n2\n", tmp), s, net.addNode(),
                ProtocolParams.DEFAULT);
        n2.run();
        s.advance(60_000);
        assertTrue(n2.dht().routingTable().contains(n1.destination()));
        assertEquals(1, n2.status().get("routingTable"));
        assertEquals(1, n2.peers().size());
        assertEquals(null, n2.status().get("builtinNumber"));
        Map<?, ?> first = (Map<?, ?>) ((java.util.List<?>) n2.status().get("builtinNodes")).get(0);
        assertEquals(n1.destination().b32(), first.get("destination"));
        assertEquals(true, first.get("answers"));
        n1.close();
        for (int i = 0; i < 40 && !Boolean.FALSE.equals(first.get("answers")); i++) {
            s.advance(600_000);
            first = (Map<?, ?>) ((java.util.List<?>) n2.status().get("builtinNodes")).get(0);
        }
        assertEquals(false, first.get("answers"), "gone, and noticed");

        // the list names another node than this one has become
        NodeDaemon n3 = new NodeDaemon(config("admin.port = 0\ndata.dir = n3\n", tmp), s, net.addNode(), ProtocolParams.DEFAULT);
        Files.writeString(tmp.resolve("builtin-nodes.txt"), dest1 + "\n" + BuiltinNodes.encode(n3.destination()) + "\n");
        NodeDaemon n4 = new NodeDaemon(config("admin.port = 0\ndata.dir = n4\n", tmp), s, net.addNode(), ProtocolParams.DEFAULT);
        assertEquals(2, ((java.util.List<?>) n4.status().get("builtinNodes")).size());
        assertTrue(Json.of(n4.status()).contains("\"builtinNumber\":null"));
        assertTrue(NodeDaemon.madeKeys(tmp, n4.destination()).contains(n4.destination().b32()));
        n3.close();
        n4.close();
        n2.close();
    }

    @Test
    void adminServerAnswersGetOnLoopbackOnly() throws Exception {
        try (AdminServer a = new AdminServer(0, Map.of("/status", () -> Json.of(Map.of("ok", true))))) {
            HttpClient h = HttpClient.newHttpClient();
            URI u = URI.create("http://127.0.0.1:" + a.port() + "/status");
            HttpResponse<String> r = h.send(HttpRequest.newBuilder(u).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, r.statusCode());
            assertEquals("{\"ok\":true}", r.body());
            assertEquals(405, h.send(HttpRequest.newBuilder(u).POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(404, h.send(HttpRequest.newBuilder(URI.create(u + "x")).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
        }
    }

    @Test
    void anAdminPortInUseIsReportedBeforeAnythingStarts() throws Exception {
        int port;
        try (ServerSocket other = new ServerSocket()) {
            other.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            port = other.getLocalPort();
            IOException e = assertThrows(IOException.class, () -> AdminServer.checkFree(port));
            assertTrue(e.getMessage().startsWith("admin.port " + port + " on 127.0.0.1 is in use"), e.getMessage());
            IOException f = assertThrows(IOException.class, () -> new AdminServer(port, Map.of()));
            assertEquals(e.getMessage(), f.getMessage());
        }
        AdminServer.checkFree(port);
    }

    @Test
    void jsonEscapes() {
        assertEquals("{\"a\":[1,true,null,\"x\\\"y\\n\\u0001\"]}",
                Json.of(Map.of("a", java.util.Arrays.asList(1, true, null, "x\"y\n\u0001"))));
    }

    @Test
    void adminServerKnowsItsOwnHostNames() {
        // L5 of the M6 audit: DNS rebinding sends the attacker's name
        for (String h : new String[] {"127.0.0.1", "127.0.0.1:7673", "localhost", "LOCALHOST:7673", "[::1]",
            "[::1]:7673"}) {
            org.junit.jupiter.api.Assertions.assertTrue(AdminServer.localHost(h), h);
        }
        for (String h : new String[] {null, "", "evil.example", "evil.example:7673", "127.0.0.1.evil.example",
            "[::2]", "localhost.evil"}) {
            org.junit.jupiter.api.Assertions.assertFalse(AdminServer.localHost(h), String.valueOf(h));
        }
    }
}
