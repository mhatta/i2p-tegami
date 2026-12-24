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

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import kotlin.concurrent.thread

/**
 * Looks for mail every so often, also when the app is closed or the device
 * was restarted. Android chooses the moment, and while the device lies unused
 * it lets a check wait. No network is asked for: only the router uses one.
 */
class CheckJob : JobService() {
    private var checker: Checker? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as TegamiApplication
        thread(name = "Tegami check") {
            val c = Checker(app.host, app.notices)
            synchronized(this) { checker = c }
            try {
                c.run()
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        synchronized(this) { checker?.stop() }
        return false // the next one comes anyway
    }

    companion object {
        private const val ID = 1

        /** Checks every [minutes] from now on, or no longer for 0; leaves a schedule alone that is the same. */
        fun schedule(context: Context, minutes: Int) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (minutes == 0) {
                jobs.cancel(ID)
                return
            }
            val interval = minutes * 60_000L
            if (jobs.getPendingJob(ID)?.intervalMillis == interval) {
                return
            }
            jobs.schedule(
                JobInfo.Builder(ID, ComponentName(context, CheckJob::class.java))
                    .setPeriodic(interval)
                    .setPersisted(true)
                    .build(),
            )
        }
    }
}
