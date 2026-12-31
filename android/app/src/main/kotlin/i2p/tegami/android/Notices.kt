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

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import i2p.tegami.client.ClientException
import java.io.IOException
import java.util.logging.Level
import java.util.logging.Logger

/** The notifications. None says who wrote or about what: they show on the lock screen, and other apps can read them. */
class Notices(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)

    init {
        manager.createNotificationChannelsCompat(
            listOf(
                NotificationChannelCompat.Builder(MAIL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                    .setName(context.getString(R.string.channel_mail)).build(),
                NotificationChannelCompat.Builder(STAY, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(context.getString(R.string.channel_stay)).setShowBadge(false).build(),
            ),
        )
    }

    /** Whether the user lets this app show any. */
    val allowed: Boolean
        get() = manager.areNotificationsEnabled()

    /** Tells of mail that came since anybody last asked, unless the user is looking; to be asked again and again. */
    fun newMail(host: ClientHost) {
        val unseen = try {
            host.client.unseen()
        } catch (_: ClientException) { // locked
            return
        } catch (e: IOException) {
            LOG.log(Level.WARNING, "cannot count the mail", e)
            return
        } catch (e: RuntimeException) { // such as a store that cannot be read, which the screens tell of
            LOG.log(Level.WARNING, "cannot count the mail", e)
            return
        }
        if (host.newMail.came(unseen, host.shown)) {
            newMail(unseen)
        }
    }

    private fun newMail(unseen: Int) = show(
        MAIL_ID,
        builder(MAIL, context.resources.getQuantityString(R.plurals.notice_mail, unseen, unseen))
            .setCategory(Notification.CATEGORY_EMAIL),
    )

    /** The store is closed, so no mail arrives. */
    fun openOnce() = show(
        LOCKED_ID,
        builder(MAIL, context.getString(R.string.notice_locked)).setContentText(context.getString(R.string.notice_locked_text)),
    )

    fun mailSeen() = manager.cancel(MAIL_ID)

    fun opened() = manager.cancel(LOCKED_ID)

    fun stay(sending: Boolean): Notification =
        builder(STAY, context.getString(if (sending) R.string.notice_sending else R.string.notice_stay))
            .setAutoCancel(false).setOngoing(true).setSilent(true).build()

    private fun builder(channel: String, title: String) = NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_mail)
        .setColor(SEAL)
        .setContentTitle(title)
        .setAutoCancel(true)
        .setContentIntent(
            PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )

    @SuppressLint("MissingPermission") // asked just before
    private fun show(id: Int, b: NotificationCompat.Builder) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) {
            manager.notify(id, b.build())
        }
    }

    companion object {
        private val LOG = Logger.getLogger(Notices::class.java.name)
        private const val MAIL = "mail"
        private const val STAY = "stay"
        private const val MAIL_ID = 1
        private const val LOCKED_ID = 2
        const val STAY_ID = 3
        private const val SEAL = 0xFFB3402F.toInt()
    }
}
