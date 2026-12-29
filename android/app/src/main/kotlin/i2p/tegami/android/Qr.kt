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

import android.graphics.Bitmap
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import i2p.tegami.crypto.Address
import i2p.tegami.crypto.InvalidAddressException
import i2p.tegami.crypto.OldAddressException
import i2p.tegami.crypto.ReserveCopy

/** Reads QR codes, on the device and from memory: no picture is kept. */
object Qr {
    /** What the code in a picture of the camera says; [luminance] has [stride] bytes a row. */
    fun read(luminance: ByteArray, stride: Int, width: Int, height: Int): String? =
        read(PlanarYUVLuminanceSource(luminance, stride, height, 0, 0, width, height, false))

    fun read(b: Bitmap): String? {
        val pixels = IntArray(b.width * b.height)
        b.getPixels(pixels, 0, b.width, 0, 0, b.width, b.height)
        return read(RGBLuminanceSource(b.width, b.height, pixels))
    }

    /** Dark on light, or light on dark as an app in its dark theme may show it. */
    private fun read(s: LuminanceSource): String? = decode(s) ?: decode(s.invert())

    private fun decode(s: LuminanceSource): String? = try {
        QRCodeReader().decode(BinaryBitmap(HybridBinarizer(s)), mapOf(DecodeHintType.TRY_HARDER to true)).text
    } catch (_: ReaderException) {
        null
    }

    /** Whether a code holds the copy of a reserve key: a secret, so it must not be taken for an address. */
    fun isCopy(text: String): Boolean = try {
        ReserveCopy.parse(text).destroy()
        true
    } catch (_: InvalidAddressException) {
        false
    }

    /** The Tegami address that a code holds (spec 4.3), without the domain; null if it holds something else. */
    fun address(text: String): String? = try {
        Address.parseMailAddress(text.trim()).toString()
    } catch (_: OldAddressException) {
        text.trim().lowercase().removeSuffix("@tegami") // whoever takes it says what is wrong with it
    } catch (_: InvalidAddressException) {
        null
    }
}
