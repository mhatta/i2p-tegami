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
import java.time.Duration

/**
 * The one client of the app, for as long as the process lives.
 *
 * [start] makes the client; tests give one that runs on the simulated network.
 */
class ClientHost(
    context: Context,
    private val start: (ClientConfig, I2cpConfig) -> TegamiClient = { config, router ->
        TegamiClient(config).apply { connect(router) }
    },
) {
    private val dataDir = File(context.noBackupFilesDir, "tegami")
    private val prefs: SharedPreferences = context.getSharedPreferences("app", Context.MODE_PRIVATE)
    private val config: ClientConfig

    /** The master key of a store without a password. */
    val deviceKey = DeviceKey(File(dataDir, "device.key"))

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
        config = ClientConfig(dataDir.toPath(), nodes, 0, POLL, ClientConfig.AutoLock.SCREEN)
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

    /**
     * Goes to a router elsewhere, with a new client; only before the store is
     * made, since the new client's is locked.
     */
    @Synchronized
    fun setRouter(address: String) {
        require(isAddress(address))
        prefs.edit { putString(ROUTER, address.trim()) }
        client.close()
        client = start(config, router)
    }

    companion object {
        const val DEFAULT_ROUTER = "127.0.0.1:7654"

        /** How often to look for mail. Only while the process lives: nothing wakes the app for it yet. */
        private val POLL: Duration = Duration.ofHours(1)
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
