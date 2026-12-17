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

import static i2p.tegami.dht.TestPackets.P;
import static i2p.tegami.dht.TestPackets.R;
import static i2p.tegami.dht.TestPackets.T0;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import i2p.tegami.crypto.CompositeSignature;
import i2p.tegami.protocol.Bytes32;
import i2p.tegami.protocol.data.DataPacket;
import i2p.tegami.protocol.data.KeyBundle;

/** The storage rules on disk, and what survives a restart. */
class FilePacketStoreTest extends LocalStorageTest {
    @TempDir
    Path dir;

    @Override
    PacketStore newStore() throws Exception {
        return FilePacketStore.open(dir, P);
    }

    @Test
    void contentsSurviveReopening() throws Exception {
        TestPackets.Mail m = TestPackets.mail();
        TestPackets.Mail d = TestPackets.mail();
        Bytes32 mbx = Bytes32.random(R);
        KeyBundle b = TestPackets.bundle(CompositeSignature.generate(R), T0);
        s.store(m.packet(), T0);
        s.store(m.entry(mbx), T0 + 1);
        s.store(b, T0);
        s.store(d.packet(), T0);
        s.deleteEmail(d.key(), d.da(), T0 + 2);

        FilePacketStore again = FilePacketStore.open(dir, P);
        LocalStorage s2 = new LocalStorage(again, config);
        assertEquals(0, again.skipped());
        assertArrayEquals(s.counts(), s2.counts());
        assertArrayEquals(s.retrieve(DataPacket.TYPE_EMAIL, m.key()).data(),
                s2.retrieve(DataPacket.TYPE_EMAIL, m.key()).data());
        assertArrayEquals(s.retrieve(DataPacket.TYPE_INDEX, mbx).data(), s2.retrieve(DataPacket.TYPE_INDEX, mbx).data());
        assertArrayEquals(b.encode(), s2.retrieve(DataPacket.TYPE_BUNDLE, b.bkey()).data());
        assertArrayEquals(s.deletionQuery(d.key()).data(), s2.deletionQuery(d.key()).data());
    }

    @Test
    void unreadableFilesAreSkipped() throws Exception {
        TestPackets.Mail m = TestPackets.mail();
        s.store(m.packet(), T0);
        String hex = m.key().toHex();
        Path f = dir.resolve("email").resolve(hex.substring(0, 2)).resolve(hex);
        Files.write(f, new byte[] {1, 2, 3});
        Path wrongName = dir.resolve("email").resolve("00").resolve("00".repeat(32));
        Files.createDirectories(wrongName.getParent());
        Files.write(wrongName, TestPackets.mail().packet().encode());
        FilePacketStore again = FilePacketStore.open(dir, P);
        assertEquals(2, again.skipped());
        assertEquals(List.of(), again.emailKeys());
    }
}
