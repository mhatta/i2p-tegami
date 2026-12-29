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

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import i2p.tegami.android.ui.qrCode
import i2p.tegami.crypto.ReserveCopy
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The codes that the app shows are the codes that it reads. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class QrTest {
    private val address = "tg1alimy3xe6bjx2mihm2yd2k32r3vul2te3cctxtwwqwx5juetsy553kns52zq"

    /** The code as grey values, [module] pixels a module, on a page of [width] x [height] with rows of [stride] bytes. */
    private fun page(text: String, module: Int, width: Int, height: Int, stride: Int, dark: Int, light: Int, quarterTurns: Int = 0): ByteArray {
        val m = qrCode(text)
        val left = (width - m.width * module) / 2
        val top = (height - m.height * module) / 2
        return ByteArray(stride * (height - 1) + width) { i -> // as a camera gives it: the last row ends where the picture does
            val x = i % stride
            val y = i / stride
            var mx = Math.floorDiv(x - left, module)
            var my = Math.floorDiv(y - top, module)
            repeat(quarterTurns) { val t = mx; mx = my; my = m.width - 1 - t }
            val on = mx in 0 until m.width && my in 0 until m.height && m.get(mx, my).toInt() == 1
            (if (on) dark else light).toByte()
        }
    }

    @Test
    fun readsWhatTheCameraSees() {
        val text = "$address@tegami"
        for (turns in 0..3) {
            assertEquals(text, Qr.read(page(text, 6, 1280, 720, 1344, 40, 210, turns), 1344, 1280, 720))
        }
        assertEquals("light on dark", text, Qr.read(page(text, 6, 1280, 720, 1280, 220, 20), 1280, 1280, 720))
        assertEquals(null, Qr.read(ByteArray(640 * 480) { (it * 31 % 251).toByte() }, 640, 640, 480))
        assertEquals("all of one grey", null, Qr.read(ByteArray(640 * 480), 640, 640, 480))
    }

    @Test
    fun readsAPicture() {
        val g = page(address, 5, 400, 500, 400, 0, 255)
        val b = Bitmap.createBitmap(400, 500, Bitmap.Config.ARGB_8888)
        for (y in 0 until 500) for (x in 0 until 400) b.setPixel(x, y, if (g[y * 400 + x].toInt() == 0) Color.BLACK else Color.WHITE)
        assertEquals(address, Qr.read(b))
    }

    @Test
    fun takesNothingButAnAddress() {
        assertEquals(address, Qr.address("$address@tegami"))
        assertEquals(address, Qr.address(" $address\n"))
        for (t in listOf("", "https://example.org/", "$address@example.org", address.dropLast(1) + "a", "tg1")) {
            assertEquals(t, null, Qr.address(t))
        }
    }

    @Test
    fun aCopyOfAReserveKeyIsNoAddress() {
        val copy = ReserveCopy(ByteArray(32) { 7 }, ByteArray(32) { 9 }).toString()
        assertEquals(null, Qr.address(copy))
        assertEquals(true, Qr.isCopy(copy))
        assertEquals(false, Qr.isCopy(address))
        assertEquals(copy, Qr.read(page(copy, 6, 1280, 720, 1280, 40, 210), 1280, 1280, 720))
    }

    /** An address of 0.3.0 is taken, so that whatever gets it can say what is wrong with it. */
    @Test
    fun readsOldAddresses() {
        val old = "tg1ae5s4uzyipbzge4i5j5ifpaaczwvl33aq7zcazrswlux3teiqsqcup5eitaq"
        assertEquals(old, Qr.address("$old@tegami"))
        assertEquals(old, Qr.address(" ${old.uppercase()}\n"))
        assertEquals(null, Qr.address(old.dropLast(1) + "a"))
    }
}
