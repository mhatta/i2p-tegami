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

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The master key of a store without a password (spec 10.1): random, and kept
 * in [file] encrypted under a key that does not leave the Android Keystore.
 * It protects the store when its files are copied off the device, not against
 * whoever can open the app.
 */
class DeviceKey(
    private val file: File,
    private val wrappingKey: () -> SecretKey = ::keystoreKey,
) {
    /** Makes a new master key and keeps it. The caller wipes the copy returned. */
    fun create(): ByteArray {
        val mk = ByteArray(SIZE).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.ENCRYPT_MODE, wrappingKey())
        file.writeBytes(byteArrayOf(c.iv.size.toByte()) + c.iv + c.doFinal(mk))
        return mk
    }

    /** The store has a password now. */
    fun forget() {
        file.delete()
    }

    /** The master key. The caller wipes it. */
    @Throws(IOException::class)
    fun read(): ByteArray {
        try {
            val b = file.readBytes()
            val n = b[0].toInt()
            val c = Cipher.getInstance(TRANSFORMATION)
            c.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(128, b, 1, n))
            return c.doFinal(b, 1 + n, b.size - 1 - n)
        } catch (e: GeneralSecurityException) {
            throw IOException("the Android Keystore no longer opens the master key", e)
        } catch (e: IndexOutOfBoundsException) {
            throw IOException("the file of the master key is damaged", e)
        }
    }

    companion object {
        private const val SIZE = 32
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val ALIAS = "tegami-master-key"

        private fun keystoreKey(): SecretKey {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(ALIAS, null) as SecretKey?)?.let { return it }
            val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            g.init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            return g.generateKey()
        }
    }
}
