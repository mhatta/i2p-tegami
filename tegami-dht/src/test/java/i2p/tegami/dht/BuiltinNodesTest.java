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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.I2PDestination;

/** Spec 6.4: one Base64 destination per line, # for comments. */
class BuiltinNodesTest {
    final Random rnd = new Random(3);

    @Test
    void readsDestinationsAndSkipsComments() throws Exception {
        I2PDestination a = TestPackets.destination(rnd);
        I2PDestination b = TestPackets.destination(rnd);
        String file = "# built-in nodes\n\n" + BuiltinNodes.encode(a) + "\n  " + BuiltinNodes.encode(b) + "  \n"
                + BuiltinNodes.encode(a) + "\n";
        assertEquals(List.of(a, b), BuiltinNodes.read(new StringReader(file)));
    }

    @Test
    void readsTheKeysOfNodes() throws Exception {
        I2PDestination a = TestPackets.destination(rnd);
        I2PDestination b = TestPackets.destination(rnd);
        Bytes32 key = Bytes32.random(TestPackets.R);
        String withKey = new BuiltinNodes.Entry(a, key).line();
        String file = BuiltinNodes.encode(a) + "\n" + withKey + "\n" + new BuiltinNodes.Entry(b, null).line() + "\n";
        assertEquals(List.of(new BuiltinNodes.Entry(a, key), new BuiltinNodes.Entry(b, null)),
                BuiltinNodes.entries(new StringReader(file)));
        assertEquals(List.of(a, b), BuiltinNodes.read(new StringReader(file)));
        for (String bad : List.of(withKey.substring(0, withKey.length() - 2), withKey + " x",
                withKey + "\n" + new BuiltinNodes.Entry(a, Bytes32.random(TestPackets.R)).line())) {
            assertThrows(IOException.class, () -> BuiltinNodes.read(new StringReader(bad)));
        }
    }

    @Test
    void usesI2pBase64() {
        String s = BuiltinNodes.encode(TestPackets.destination(rnd));
        assertTrue(!s.contains("+") && !s.contains("/"));
    }

    @Test
    void reportsTheBadLine() {
        String file = "# x\n" + BuiltinNodes.encode(TestPackets.destination(rnd)) + "\nnot-a-destination\n";
        IOException e = assertThrows(IOException.class, () -> BuiltinNodes.read(new StringReader(file)));
        assertTrue(e.getMessage().contains("line 3"), e.getMessage());
    }
}
