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

package i2p.tegami.protocol.fuzz;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.Fixtures;
import i2p.tegami.protocol.comm.CommPacket;
import i2p.tegami.protocol.comm.DeletionQuery;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.relay.RelayLayer;
import i2p.tegami.protocol.relay.ReturnHop;

/**
 * Valid inputs for each fuzz target, from {@link Fixtures}. {@link #main} writes
 * them as a Jazzer seed corpus: one directory per target.
 */
public final class Seeds {
    private Seeds() {
    }

    /** Target name to seeds. */
    public static Map<String, List<byte[]>> all() {
        Fixtures f = new Fixtures();
        Map<String, List<byte[]>> m = new LinkedHashMap<>();
        List<byte[]> data = new ArrayList<>();
        for (DataPacket p : f.dataPackets()) {
            data.add(p.encode());
        }
        m.put("DataPacket", data);
        List<byte[]> comm = new ArrayList<>();
        for (CommPacket p : f.commPackets()) {
            comm.add(p.encode());
        }
        m.put("CommPacket", comm);
        Bytes32 msid = Bytes32.random(f.random);
        m.put("Fragment", List.of(
                f.fragment0(msid, 3, new byte[50]).encode(Fixtures.P.fragmentSize()),
                f.fragment(msid, 2, 3, new byte[400]).encode(Fixtures.P.fragmentSize()),
                f.fragment(msid, 1, 3, new byte[0]).encode(300)));
        DeletionQuery y = new DeletionQuery(msid, msid);
        m.put("RelayLayer", List.of(RelayLayer.execute(5, y).encode()));
        m.put("ReturnHop", List.of(new ReturnHop(true, f.node1.destination, new byte[32], 9).encode()));
        m.put("Destination", List.of(f.node1.destination.encoded()));
        return m;
    }

    public static void main(String[] args) throws IOException {
        Path root = Path.of(args.length > 0 ? args[0] : "build/fuzz-corpus");
        for (Map.Entry<String, List<byte[]>> e : all().entrySet()) {
            Path dir = root.resolve(e.getKey());
            Files.createDirectories(dir);
            int i = 0;
            for (byte[] seed : e.getValue()) {
                Files.write(dir.resolve("seed-" + i++), seed);
            }
        }
        System.out.println("wrote seeds to " + root);
    }
}
