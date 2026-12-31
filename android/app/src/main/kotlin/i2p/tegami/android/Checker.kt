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

import i2p.tegami.client.ClientException
import i2p.tegami.client.Status
import java.io.IOException
import java.util.logging.Level
import java.util.logging.Logger

/**
 * One look for mail while nobody looks at the app. The process may have been
 * started for it, so the node has to find its way into the network first.
 *
 * @param sleep waits that many milliseconds; tests let the simulated network run meanwhile
 */
class Checker(private val host: ClientHost, private val notices: Notices, private val sleep: (Long) -> Unit = Thread::sleep) {
    /** What came of it. */
    enum class Outcome {
        /** There is no store yet. */
        NOTHING_TO_DO,

        /** Only the password opens the store, and it was not given since the process started. */
        LOCKED,

        /** The router or the other nodes could not be reached, or the time was up. */
        UNFINISHED,
        DONE,
    }

    @Volatile
    private var stopped = false

    /** Ends [run] soon: Android wants the job to stop. */
    fun stop() {
        stopped = true
    }

    fun run(): Outcome = try {
        check()
    } catch (e: ClientException) {
        LOG.log(Level.INFO, "the check failed", e) // closed or connected elsewhere meanwhile
        Outcome.UNFINISHED
    } catch (e: IOException) {
        LOG.log(Level.WARNING, "the check failed", e)
        Outcome.UNFINISHED
    } catch (e: RuntimeException) { // nobody is there to see the app go down, and it would do so every hour
        LOG.log(Level.SEVERE, "the check failed", e)
        Outcome.UNFINISHED
    }

    private fun check(): Outcome {
        val client = host.client
        val s = client.status()
        if (!s.initialized) {
            return Outcome.NOTHING_TO_DO
        }
        if (!s.unlocked && !s.screenLocked) {
            if (s.password) {
                if (!host.toldLocked) { // once, not every hour
                    host.toldLocked = true
                    notices.openOnce()
                }
                return Outcome.LOCKED
            }
            client.unlockWithKey(host.deviceKey::read)
        }
        client.connectNow()
        var left = LIMIT_MS
        fun until(done: () -> Boolean): Boolean {
            while (!done()) {
                if (stopped || left <= 0) {
                    return false
                }
                sleep(STEP_MS)
                left -= STEP_MS
            }
            return true
        }
        if (!until { client.status().let { it.node == Status.NodeState.RUNNING && it.peers > 0 } }) {
            return Outcome.UNFINISHED
        }
        notices.newMail(host) // what came since the last time
        client.check()
        val finished = until { !client.checking() }
        notices.newMail(host)
        // copies that waited when the process ended go out now
        val sent = until { !client.sending() }
        return if (finished && sent) Outcome.DONE else Outcome.UNFINISHED
    }

    companion object {
        private val LOG = Logger.getLogger(Checker::class.java.name)
        private const val STEP_MS = 1_000L

        /** Android ends a job after ten minutes. */
        private const val LIMIT_MS = 9 * 60_000L
    }
}
