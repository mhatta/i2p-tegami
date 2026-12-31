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

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Keeps the process alive while it holds something that would be lost with
 * it: the key of a store with a password, without which no mail can be
 * received, or a mail on its way. It does nothing else; [CheckJob] checks.
 */
class StayService : Service() {
    // not the main thread: the client answers only after a password was tried
    private val thread = HandlerThread("Tegami stays")
    private lateinit var handler: Handler
    private lateinit var wakeLock: PowerManager.WakeLock
    @Volatile
    private var sending: Boolean? = null
    private val awake = KeepAwake()

    override fun onCreate() {
        super.onCreate()
        running = true
        thread.start()
        handler = Handler(thread.looper)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tegami:sending").apply { setReferenceCounted(false) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android wants it within seconds after each start, or ends the app; the client may be busy with a password for longer
        show(sending == true)
        handler.post(::look)
        return START_NOT_STICKY // a new process would not have the key
    }

    private fun show(sending: Boolean) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, Notices.STAY_ID, (application as TegamiApplication).notices.stay(sending), type)
    }

    private fun look() {
        handler.removeCallbacksAndMessages(null)
        val app = application as TegamiApplication
        val now = app.host.client.sending()
        if (now != sending) {
            show(now)
            if (!now) {
                wakeLock.release()
            }
            sending = now
        }
        if (awake.extend(if (now) app.host.client.storedParts() else null)) {
            wakeLock.acquire(KeepAwake.PATIENCE_MS) // from now, also if it is held
        }
        app.notices.newMail(app.host) // the rest of a long mail comes after the check that found its beginning
        if (needed(app.host)) {
            handler.postDelayed(::look, LOOK_MS)
        } else {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        running = false
        thread.quit()
        wakeLock.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private val LOG = Logger.getLogger(StayService::class.java.name)
        private const val LOOK_MS = 10_000L

        @Volatile
        private var running = false

        fun needed(host: ClientHost): Boolean {
            val s = host.client.status()
            val open = s.unlocked || s.screenLocked
            return host.client.sending() || (open && s.password && !s.movedAway && host.stay && host.checkMinutes > 0)
        }

        /**
         * Starts it if there is a need; it ends by itself. Android refuses
         * unless the app is on a screen that is on, so this
         * is asked again and again while the app is open.
         */
        fun startIfNeeded(context: Context, host: ClientHost) {
            if (!running && needed(host)) {
                try {
                    ContextCompat.startForegroundService(context, Intent(context, StayService::class.java))
                } catch (e: IllegalStateException) { // the user left the app just now
                    LOG.log(Level.INFO, "cannot stay running", e)
                }
            }
        }
    }
}
