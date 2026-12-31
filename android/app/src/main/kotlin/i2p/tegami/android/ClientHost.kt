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

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import i2p.tegami.client.ClientConfig
import i2p.tegami.client.TegamiClient
import i2p.tegami.transport.i2cp.I2cpConfig
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The one client of the app, for as long as the process lives.
 *
 * [start] makes the client; tests give one that runs on the simulated network.
 */
class ClientHost(
    context: Context,
    makeDeviceKey: (File) -> DeviceKey = { DeviceKey(it) },
    private val start: (ClientConfig, I2cpConfig) -> TegamiClient = { config, router ->
        TegamiClient(config).apply { connect(router) }
    },
) {
    private val dataDir = File(context.noBackupFilesDir, "tegami")
    private val prefs: SharedPreferences = context.getSharedPreferences("app", Context.MODE_PRIVATE)
    private val config: ClientConfig

    /** The master key of a store without a password. */
    val deviceKey = makeDeviceKey(File(dataDir, "device.key"))

    @Volatile
    var client: TegamiClient
        private set

    init {
        dataDir.mkdirs()
        // before the first I2P class is loaded: where it keeps its files
        val i2p = File(dataDir, "i2p").apply { mkdirs() }.path
        for (dir in listOf("base", "config", "router", "app", "log", "pid", "temp")) {
            System.setProperty("i2p.dir.$dir", i2p)
        }
        val nodes = File(dataDir, "builtin-nodes.txt").toPath()
        context.assets.open("builtin-nodes.txt").use {
            Files.copy(it, nodes, StandardCopyOption.REPLACE_EXISTING) // a new release brings a new list
        }
        // of a backup during which the process ended; it opens with the password of then
        context.cacheDir.listFiles { f -> f.name.startsWith(BACKUP_FILE) }?.forEach { it.delete() }
        config = ClientConfig(dataDir.toPath(), nodes, 0, null, ClientConfig.AutoLock.SCREEN)
        client = start(config, router)
    }

    /** Where the router is, as `host:port`. */
    val routerAddress: String
        get() = prefs.getString(ROUTER, null) ?: DEFAULT_ROUTER

    private val router: I2cpConfig
        get() = I2cpConfig.parse(routerAddress)

    /** Whether the user went on from the screen about the router. */
    var routerDone: Boolean
        get() = prefs.getBoolean(ROUTER_DONE, false)
        set(value) = prefs.edit { putBoolean(ROUTER_DONE, value) }

    /** How often [CheckJob] looks for mail; 0 for only when asked. */
    var checkMinutes: Int
        get() = prefs.getInt(CHECK, 60)
        set(value) {
            prefs.edit { putInt(CHECK, value) }
            scheduleChecks()
        }

    /** Whether [StayService] may keep a store with a password open. */
    var stay: Boolean
        get() = prefs.getBoolean(STAY, true)
        set(value) = prefs.edit { putBoolean(STAY, value) }

    /** Whether the user answered to the offer of notifications. */
    var askedForNotices: Boolean
        get() = prefs.getBoolean(ASKED, false)
        set(value) = prefs.edit { putBoolean(ASKED, value) }

    /** Whether the user was told that the store is closed, since it was last open. */
    var toldLocked: Boolean
        get() = prefs.getBoolean(TOLD_LOCKED, false)
        set(value) = prefs.edit { putBoolean(TOLD_LOCKED, value) }

    val newMail = NewMail()

    /** Whether the app is on the screen. */
    @Volatile
    var shown = false

    private val appContext = context.applicationContext

    fun scheduleChecks() = CheckJob.schedule(appContext, checkMinutes)

    fun stayIfNeeded() = StayService.startIfNeeded(appContext, this)

    /**
     * Goes to a router elsewhere, with a new client, whose store is locked.
     */
    @Synchronized
    fun setRouter(address: String) {
        require(isAddress(address))
        prefs.edit { putString(ROUTER, address.trim()) }
        client.close()
        client = start(config, router)
    }

    companion object {
        /** What the names of backups in the making begin with. */
        const val BACKUP_FILE = "backup"

        const val DEFAULT_ROUTER = "127.0.0.1:7654"

        /** The choices for [checkMinutes]; Android allows no less than 15. */
        val CHECK_MINUTES = listOf(15, 60, 240, 0)
        private const val CHECK = "checkMinutes"
        private const val STAY = "stay"
        private const val TOLD_LOCKED = "toldLocked"
        private const val ASKED = "askedForNotices"
        private const val ROUTER = "router"
        private const val ROUTER_DONE = "routerDone"

        /** Whether this is `host:port`. */
        fun isAddress(address: String): Boolean = try {
            I2cpConfig.parse(address.trim())
            true
        } catch (_: IllegalArgumentException) {
            false
        }
    }
}
