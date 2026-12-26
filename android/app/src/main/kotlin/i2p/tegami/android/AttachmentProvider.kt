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

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.webkit.MimeTypeMap
import java.io.FileNotFoundException
import java.util.UUID

/**
 * Lets one other app, which the user chose, read one attachment. It is read
 * from the memory of this process and never written to a file; the address of
 * it is random, and dead, for an app that has it open too, once the store is
 * locked or another attachment is opened this way.
 */
class AttachmentProvider : ContentProvider() {
    private class Lent(val id: String, val name: String, val type: String, val data: ByteArray)

    override fun onCreate(): Boolean = true

    private fun find(uri: Uri): Lent? = lent?.takeIf { it.id == uri.lastPathSegment && isOpen() }

    /** The screen may be gone, and nobody there to call [takeBack], when the store locks itself. */
    private fun isOpen(): Boolean {
        val app = context?.applicationContext as? TegamiApplication ?: return true // in tests
        return app.host.client.status().unlocked.also { if (!it) takeBack() }
    }

    override fun getType(uri: Uri): String? = find(uri)?.type

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? {
        val l = find(uri) ?: return null
        val columns = (projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
            .filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
        return MatrixCursor(columns.toTypedArray(), 1).apply {
            addRow(columns.map { if (it == OpenableColumns.SIZE) l.data.size.toLong() else l.name })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val l = find(uri) ?: throw FileNotFoundException("no longer open")
        if (mode != "r") {
            throw FileNotFoundException("read only")
        }
        val storage = checkNotNull(context).getSystemService(StorageManager::class.java)
        // not a pipe: some apps, those for PDF among them, read back and forth
        return storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, Reader(l), handler)
    }

    private inner class Reader(private val l: Lent) : ProxyFileDescriptorCallback() {
        override fun onGetSize(): Long = l.data.size.toLong()

        override fun onRead(offset: Long, size: Int, to: ByteArray): Int {
            if (lent !== l || !isOpen()) {
                throw ErrnoException("read", OsConstants.EIO)
            }
            return piece(l.data, offset, size, to)
        }

        override fun onRelease() = Unit
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int = 0

    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = 0

    companion object {
        @Volatile
        private var lent: Lent? = null

        private val handler by lazy { Handler(HandlerThread("attachments").apply { start() }.looper) }

        internal fun piece(data: ByteArray, offset: Long, size: Int, to: ByteArray): Int {
            if (offset < 0 || offset >= data.size) {
                return 0
            }
            val n = minOf(size, data.size - offset.toInt())
            data.copyInto(to, 0, offset.toInt(), offset.toInt() + n)
            return n
        }

        /** The type for the name's ending: what the sender said it is could be anything. */
        internal fun typeOf(name: String): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                ?: "application/octet-stream"

        /** An intent that opens [data] in an app the user chooses. */
        fun lend(context: Context, name: String, data: ByteArray): Intent {
            val l = Lent(UUID.randomUUID().toString(), name.replace('/', '_'), typeOf(name), data)
            lent = l
            val uri = Uri.Builder().scheme("content").authority(context.packageName + ".attachment").appendPath(l.id).build()
            return Intent.createChooser(
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, l.type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null,
            )
        }

        fun takeBack() {
            lent = null
        }
    }
}
