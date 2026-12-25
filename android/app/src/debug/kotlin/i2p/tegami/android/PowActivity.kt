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

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import i2p.tegami.android.ui.TegamiTheme
import i2p.tegami.protocol.Bytes32
import i2p.tegami.protocol.ProofOfWork
import java.security.SecureRandom
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Measures proof of work on this device, to decide on POW_FLOOR and on what new
 * addresses ask for (docs/spec, 5.5). Debug builds only.
 */
class PowActivity : ComponentActivity() {
    private var running by mutableStateOf(false)
    private var result by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            TegamiTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text(stringResource(R.string.pow_text))
                        Button({ measure() }, enabled = !running) {
                            Text(stringResource(if (running) R.string.pow_running else R.string.pow_start))
                        }
                        Text(result, style = MaterialTheme.typography.bodyMedium)
                        if (result.isNotEmpty() && !running) {
                            OutlinedButton({ share() }) { Text(stringResource(R.string.pow_share)) }
                        }
                    }
                }
            }
        }
    }

    private fun measure() {
        running = true
        result = ""
        // as the app does it: one thread of low priority
        thread(priority = Thread.MIN_PRIORITY, isDaemon = true, name = "Tegami-compute") {
            val text = report(List(ROUNDS) { rate(ROUND_NANOS) })
            runOnUiThread {
                result = text
                running = false
            }
        }
    }

    private fun share() {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, result), null))
    }

    companion object {
        private const val ROUNDS = 3
        private const val ROUND_NANOS = 5_000_000_000L

        /** Hashes in a second. A proof that begins to count at 0 and ends at NONCE took NONCE + 1. */
        internal fun rate(nanos: Long): Double {
            val random = SecureRandom()
            var hashes = 0L
            val start = System.nanoTime()
            var end: Long
            do {
                hashes += ProofOfWork.computeEmail(Bytes32.random(random), 12).nonce() + 1
                end = System.nanoTime()
            } while (end - start < nanos)
            return hashes * 1e9 / (end - start)
        }

        /** In numbers and symbols only, so that it reads the same wherever it is sent. */
        internal fun report(rates: List<Double>): String {
            val r = rates.sorted()[rates.size / 2]
            fun time(hashes: Double): String {
                val s = hashes / r
                return if (s < 100) String.format(Locale.ROOT, "%.3f s", s) else String.format(Locale.ROOT, "%.1f min", s / 60)
            }
            return buildString {
                appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
                appendLine(rates.joinToString(" / ") { String.format(Locale.ROOT, "%.0f", it / 1000) } + " kH/s")
                for (bits in listOf(12, 14, 16, 18)) {
                    appendLine("$bits bit: ${time(Math.scalb(1.0, bits))}")
                }
                appendLine("16 fragments (12 + 16 bit): ${time(16 * (4096.0 + 65536))}")
                append("3000 fragments (12 + 12 bit): ${time(3000 * 2 * 4096.0)}")
            }
        }
    }
}
