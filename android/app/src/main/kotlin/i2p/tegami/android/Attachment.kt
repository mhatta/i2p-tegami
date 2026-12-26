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
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets
import kotlin.math.max

/** An attachment that is open; what this app can show of it. */
sealed interface Attachment {
    val name: String

    class Picture(override val name: String, val bitmap: Bitmap) : Attachment

    class PlainText(override val name: String, val text: String) : Attachment

    /** Something for another app. */
    class Other(override val name: String) : Attachment

    companion object {
        /** More is slow to lay out. */
        private const val MAX_TEXT = 256 * 1024

        /**
         * The pixels of a picture that is opened here. Some kinds need all of them in memory to
         * be read, however small they are shown: a file of a few KB could take a gigabyte.
         */
        private const val MAX_PIXELS = 64_000_000L

        /** The longer side of a picture in memory. */
        private const val MAX_SIDE = 3_000

        /**
         * What [data] is, going by its content: the type and the name are
         * whatever the sender wrote. HTML counts as text and is shown as
         * such, so that nothing in it is loaded or run.
         */
        fun of(name: String, data: ByteArray): Attachment =
            picture(data)?.let { Picture(name, it) } ?: text(data)?.let { PlainText(name, it) } ?: Other(name)

        private fun text(data: ByteArray): String? {
            if (data.size > MAX_TEXT || starts(data, 0, "%PDF")) {
                return null
            }
            val s = try {
                StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString().removePrefix("\uFEFF")
            } catch (_: CharacterCodingException) {
                return null
            }
            return s.takeUnless { t -> t.any { it < ' ' && it !in "\t\n\r\u000C" } }
        }

        private fun starts(data: ByteArray, at: Int, with: String): Boolean =
            data.size >= at + with.length && with.indices.all { data[at + it] == with[it].code.toByte() }

        /** Whether it is a picture of one of the common kinds; the others go to other apps. */
        private fun isPicture(d: ByteArray): Boolean = starts(d, 0, "\u00FF\u00D8\u00FF") || starts(d, 0, "\u0089PNG\r\n") ||
            starts(d, 0, "GIF8") || starts(d, 0, "RIFF") && starts(d, 8, "WEBP")

        /** The picture, made smaller while it is read if it is large, and the right way up. */
        private fun picture(data: ByteArray): Bitmap? {
            if (!isPicture(data)) {
                return null
            }
            return try {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(data, 0, data.size, o)
                when {
                    !fits(o.outWidth, o.outHeight) -> null
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> decode(data)
                    else -> decodeOld(data, o)
                }
            } catch (_: IOException) { // broken
                null
            } catch (_: RuntimeException) { // broken, too
                null
            } catch (_: OutOfMemoryError) {
                null
            }
        }

        internal fun fits(width: Int, height: Int): Boolean = width > 0 && height > 0 && width.toLong() * height <= MAX_PIXELS

        @androidx.annotation.RequiresApi(Build.VERSION_CODES.P)
        private fun decode(data: ByteArray): Bitmap =
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data))) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                d.setTargetSampleSize(sample(info.size.width, info.size.height))
            }

        private fun decodeOld(data: ByteArray, o: BitmapFactory.Options): Bitmap? {
            o.inSampleSize = Integer.highestOneBit(2 * sample(o.outWidth, o.outHeight) - 1)
            o.inJustDecodeBounds = false
            val b = BitmapFactory.decodeByteArray(data, 0, data.size, o) ?: return null
            val turn = when (ExifInterface(ByteArrayInputStream(data)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> return b
            }
            return Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(turn) }, true)
        }

        /** By how much to divide the sides. */
        internal fun sample(width: Int, height: Int): Int = (max(width, height) + MAX_SIDE - 1) / MAX_SIDE
    }
}
