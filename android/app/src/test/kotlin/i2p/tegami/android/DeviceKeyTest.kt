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

package i2p.tegami.android

import java.io.File
import java.io.IOException
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeviceKeyTest {
    @get:Rule
    val tmp = TemporaryFolder()

    // the Android Keystore exists on a device only
    private fun key(f: File, b: Int) = DeviceKey(f) { SecretKeySpec(ByteArray(32) { b.toByte() }, "AES") }

    @Test
    fun theKeyIsKeptEncrypted() {
        val f = tmp.newFile()
        val mk = key(f, 1).create()
        assertArrayEquals(mk, key(f, 1).read())
        assertFalse(f.readBytes().toList().windowed(32).contains(mk.toList()))
        assertThrows(IOException::class.java) { key(f, 2).read() }
        f.writeBytes(f.readBytes().copyOf(20))
        assertThrows(IOException::class.java) { key(f, 1).read() }
        f.writeBytes(ByteArray(0))
        assertThrows(IOException::class.java) { key(f, 1).read() }
    }
}
