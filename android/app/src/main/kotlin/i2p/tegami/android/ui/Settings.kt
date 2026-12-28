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

package i2p.tegami.android.ui

import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import i2p.tegami.android.ClientHost
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.Place
import i2p.tegami.android.R
import i2p.tegami.client.RelayMode
import i2p.tegami.client.Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val AUTO_LOCK = listOf(5, 30, 60, 240, 1440, 0)

@Composable
fun SettingsScreen(model: MainViewModel, s: Status) {
    val context = LocalContext.current
    TabScreen(model, R.string.settings) {
        val c = model.choices
        if (c == null) {
            Waiting()
            return@TabScreen
        }
        val free = !model.working
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Heading(R.string.set_check)
            Column(Modifier.selectableGroup()) {
                ClientHost.CHECK_MINUTES.forEach { m ->
                    ChoiceRow(
                        if (m == 0) stringResource(R.string.set_check_manual) else duration(m),
                        stringResource(
                            when (m) {
                                15 -> R.string.set_check_15
                                60 -> R.string.set_check_60
                                240 -> R.string.set_check_240
                                else -> R.string.set_check_0
                            },
                        ),
                        c.checkMinutes == m, free,
                    ) { model.setCheckMinutes(m) }
                }
            }
            if (s.password && c.checkMinutes > 0) {
                SwitchRow(stringResource(R.string.set_stay), stringResource(R.string.set_stay_note), c.stay, free, change = model::setStay)
            }
            if (!c.noticesAllowed) {
                LinkRow(stringResource(R.string.set_notices), stringResource(R.string.set_notices_off)) {
                    context.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                    )
                }
            }
            Line()
            LinkRow(stringResource(R.string.privacy), stringResource(R.string.privacy_note)) { model.go(Place.Privacy) }
            LinkRow(stringResource(R.string.blocked), if (model.blocked.isEmpty()) stringResource(R.string.blocked_none) else null, model.blocked.size.takeIf { it > 0 }?.toString()) {
                model.go(Place.Blocked)
            }
            if (s.password) {
                AutoLock(model, c.store.autoLockMinutes, free)
                LinkRow(stringResource(R.string.set_lock_now), null) { model.lockNow() }
            }
            LinkRow(
                stringResource(if (s.password) R.string.set_password_change else R.string.set_password_first),
                if (s.password) null else stringResource(R.string.set_password_first_note),
            ) { model.go(Place.Password) }
            KeepSent(model, c.store.keepSentContent, free)
            LinkRow(stringResource(R.string.backup), stringResource(R.string.backup_note)) { model.go(Place.Backup) }
            Line()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                LinkRow(stringResource(R.string.set_language), stringResource(R.string.set_language_note)) {
                    context.startActivity(
                        Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                    )
                }
            }
            HomeIconRow()
            RouterRow(model, s)
            LinkRow(stringResource(R.string.licences), stringResource(R.string.licences_note)) { model.go(Place.Licences) }
            Quiet(
                "I2P-Tegami " + remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() },
                Modifier.padding(20.dp),
            )
        }
    }
}

/** What the licences of Tegami and of the libraries in it ask to be shown. */
@Composable
fun LicencesScreen(model: MainViewModel) {
    val assets = LocalContext.current.assets
    // by the paragraph: laid out as one text, they take a second
    val paragraphs by produceState(emptyList<String>()) {
        value = withContext(Dispatchers.IO) {
            listOf("THIRD-PARTY.md", "Apache-2.0.txt", "LICENSE").flatMap { f ->
                assets.open(f).bufferedReader().use { it.readText() }.trim('\n').split(Regex("\n{2,}"))
            }
        }
    }
    Scaffold(topBar = { BackBar(stringResource(R.string.licences), { model.back() }) }) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(paragraphs) { Text(it.trimIndent(), style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun RouterRow(model: MainViewModel, s: Status) {
    var changing by rememberSaveable { mutableStateOf(false) }
    val state = when (s.node!!) {
        Status.NodeState.RUNNING -> R.string.router_connected
        Status.NodeState.STARTING -> R.string.router_connecting
        Status.NodeState.FAILED -> R.string.router_failed
    }
    LinkRow(stringResource(R.string.set_router), stringResource(state, model.routerAddress)) { changing = true }
    if (changing) {
        RouterAddressDialog(model) { changing = false }
    }
}

@Composable
private fun AutoLock(model: MainViewModel, minutes: Int, enabled: Boolean) {
    var open by remember { mutableStateOf(false) }
    Box {
        LinkRow(stringResource(R.string.set_auto_lock), stringResource(R.string.set_auto_lock_note), after(minutes), enabled) { open = true }
        DropdownMenu(open, { open = false }) {
            AUTO_LOCK.forEach { m -> DropdownMenuItem({ Text(after(m)) }, { open = false; model.setAutoLock(m) }) }
        }
    }
}

@Composable
private fun after(minutes: Int) = if (minutes == 0) stringResource(R.string.never) else duration(minutes)

@Composable
private fun duration(minutes: Int): String =
    if (minutes < 60) {
        pluralStringResource(R.plurals.minutes, minutes, minutes)
    } else {
        pluralStringResource(R.plurals.hours, minutes / 60, minutes / 60)
    }

@Composable
private fun KeepSent(model: MainViewModel, keep: Boolean, enabled: Boolean) {
    var asking by rememberSaveable { mutableStateOf(false) }
    SwitchRow(stringResource(R.string.set_keep_sent), stringResource(R.string.set_keep_sent_note), keep, enabled) {
        if (it) model.setKeepSent(true, false) else asking = true
    }
    if (asking) {
        Ask(
            stringResource(R.string.forget_title), stringResource(R.string.forget_text),
            stringResource(R.string.forget_yes), stringResource(R.string.forget_no),
            { asking = false; model.setKeepSent(false, true) }, { asking = false; model.setKeepSent(false, false) },
            close = { asking = false },
        )
    }
}

@Composable
fun PrivacyScreen(model: MainViewModel, s: Status) {
    Scaffold(topBar = { BackBar(stringResource(R.string.privacy), { model.back() }) }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            Box(Modifier.padding(horizontal = 20.dp)) { ProblemText(model.problem) }
            Surface(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), MaterialTheme.shapes.medium, MaterialTheme.colorScheme.surfaceVariant) {
                val r = s.relays
                Text(
                    when {
                        r.inUse -> stringResource(R.string.privacy_relayed, r.known, r.needed)
                        r.mode == RelayMode.ALWAYS -> stringResource(R.string.privacy_waiting, r.known, r.needed)
                        else -> stringResource(R.string.privacy_direct, r.known, r.needed)
                    },
                    Modifier.fillMaxWidth().padding(18.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            val c = model.choices?.store ?: return@Column
            val free = !model.working
            Heading(R.string.relays)
            Column(Modifier.selectableGroup()) {
                ChoiceRow(stringResource(R.string.relays_auto), stringResource(R.string.relays_auto_note), c.relays == RelayMode.AUTO, free) {
                    model.setRelays(RelayMode.AUTO)
                }
                ChoiceRow(stringResource(R.string.relays_always), stringResource(R.string.relays_always_note), c.relays == RelayMode.ALWAYS, free) {
                    model.setRelays(RelayMode.ALWAYS)
                }
                ChoiceRow(stringResource(R.string.relays_off), stringResource(R.string.relays_off_note), c.relays == RelayMode.OFF, free) {
                    model.setRelays(RelayMode.OFF)
                }
            }
            Line()
            SwitchRow(
                stringResource(R.string.delay_deletions), stringResource(R.string.delay_deletions_note), c.delayDeletions, free,
                change = model::setDelayDeletions,
            )
            SwitchRow(
                stringResource(R.string.confirm_delivery), stringResource(R.string.confirm_delivery_note), c.confirmDelivery, free,
                change = model::setConfirmDelivery,
            )
        }
    }
}

@Composable
internal fun Heading(text: Int) {
    Text(
        stringResource(text), Modifier.padding(start = 20.dp, top = 16.dp, end = 20.dp, bottom = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
    )
}

@Composable
private fun Line() {
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun LinkRow(title: String, note: String?, value: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled, onClick = onClick).heightIn(min = 60.dp).padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            if (note != null) {
                Quiet(note)
            }
        }
        if (value != null) {
            Text(value, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** For apps that do not come from Google Play, few launchers put an icon on the home screen by themselves. */
@Composable
private fun HomeIconRow() {
    val context = LocalContext.current
    val shortcuts = remember { context.getSystemService(ShortcutManager::class.java) }
    val open = remember { context.packageManager.getLaunchIntentForPackage(context.packageName) }
    if (shortcuts?.isRequestPinShortcutSupported != true || open == null) {
        return
    }
    val name = stringResource(R.string.app_name)
    LinkRow(stringResource(R.string.set_home_icon), stringResource(R.string.set_home_icon_note)) {
        shortcuts.requestPinShortcut(
            ShortcutInfo.Builder(context, "open").setShortLabel(name)
                .setIcon(Icon.createWithResource(context, R.mipmap.ic_launcher)).setIntent(open).build(),
            null,
        )
    }
}
