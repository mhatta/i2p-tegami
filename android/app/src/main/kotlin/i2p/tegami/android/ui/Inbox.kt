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

import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import i2p.tegami.android.Mail
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.Place
import i2p.tegami.android.R
import i2p.tegami.android.Sender
import i2p.tegami.android.shortAddress
import i2p.tegami.client.Status

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InboxScreen(model: MainViewModel, s: Status) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(stringResource(R.string.inbox), Modifier.semantics { heading() }, fontWeight = FontWeight.Bold)
                },
                actions = { IdentityMenu(model) },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            StatusLine(model, s)
            Box(Modifier.padding(horizontal = 20.dp)) { ProblemText(model.problem) }
            val mails = model.mails
            when {
                mails == null -> Waiting()
                mails.isEmpty() -> Column(
                    Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 72.dp),
                    Arrangement.spacedBy(12.dp),
                    Alignment.CenterHorizontally,
                ) {
                    Text(stringResource(R.string.inbox_empty), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(R.string.inbox_empty_text),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    OutlinedButton({ model.go(Place.Address) }) { Text(stringResource(R.string.address_title)) }
                }
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(mails, { it.summary.id() }) { m -> Row(m) { model.go(Place.Message(m.summary.id())) } }
                }
            }
        }
    }
}

/** The addresses: switch between them, look at one, make another. */
@Composable
private fun IdentityMenu(model: MainViewModel) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton({ open = true }) {
            Text(model.currentIdentity?.name.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(painterResource(R.drawable.ic_expand), null, Modifier.padding(start = 4.dp).size(18.dp))
        }
        DropdownMenu(open, { open = false }) {
            model.identities.orEmpty().forEach { i ->
                DropdownMenuItem(
                    { Text(i.name) },
                    { open = false; model.show(i.address) },
                    trailingIcon = if (i.address == model.current) ({ Icon(painterResource(R.drawable.ic_done), null) }) else null,
                )
            }
            HorizontalDivider()
            DropdownMenuItem({ Text(stringResource(R.string.address_title)) }, { open = false; model.go(Place.Address) })
            DropdownMenuItem({ Text(stringResource(R.string.address_new)) }, { open = false; model.go(Place.NewIdentity) })
        }
    }
}

@Composable
private fun StatusLine(model: MainViewModel, s: Status) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val text = when {
            s.checking -> R.string.checking
            s.node == Status.NodeState.FAILED -> R.string.status_failed
            s.node == Status.NodeState.STARTING -> R.string.status_starting
            s.peers == 0 -> R.string.status_no_peers
            s.relays.inUse -> R.string.status_relayed
            else -> R.string.status_direct
        }
        Quiet(stringResource(text), Modifier.weight(1f))
        when {
            s.checking -> CircularProgressIndicator(Modifier.padding(14.dp).size(20.dp), strokeWidth = 2.dp)
            s.node == Status.NodeState.FAILED ->
                TextButton({ model.connectNow() }) { Text(stringResource(R.string.router_retry)) }
            else -> IconButton({ model.check() }, enabled = s.ready) {
                Icon(painterResource(R.drawable.ic_refresh), stringResource(R.string.check_now))
            }
        }
    }
}

@Composable
private fun Row(m: Mail, onClick: () -> Unit) {
    val unread = stringResource(R.string.unread)
    val weight = if (m.summary.seen) FontWeight.Normal else FontWeight.Bold
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .semantics(mergeDescendants = true) { if (!m.summary.seen) stateDescription = unread }
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SenderSeal(m.sender)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    listName(m.sender), Modifier.weight(1f), fontWeight = weight,
                    style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listTime(m.summary.received),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    subject(m), Modifier.weight(1f), fontWeight = weight,
                    style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (m.summary.attachments > 0) {
                    Icon(
                        painterResource(R.drawable.ic_attachment), null, Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
fun subject(m: Mail): String =
    m.summary.subject?.takeIf { it.isNotBlank() } ?: stringResource(R.string.no_subject)

@Composable
private fun listName(s: Sender): String = when (s) {
    is Sender.Known -> s.name
    is Sender.Unknown -> stringResource(R.string.unknown_sender_short, shortAddress(s.address))
    Sender.Anonymous -> stringResource(R.string.anonymous)
}

@Composable
private fun listTime(t: Long): String = DateUtils.getRelativeTimeSpanString(LocalContext.current, t).toString()

/**
 * Who signed, at a glance: a red seal for someone in the contacts, an empty
 * one for a stranger, a dashed outline for nobody. The words say it as well.
 */
@Composable
fun SenderSeal(s: Sender) {
    val shape = MaterialTheme.shapes.small
    val outline = MaterialTheme.colorScheme.outline
    val red = MaterialTheme.colorScheme.error
    Box(Modifier.size(44.dp).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        when (s) {
            is Sender.Known -> Surface(Modifier.fillMaxSize(), shape, color = Seal, contentColor = Color.White) {
                Box(contentAlignment = Alignment.Center) { Letter(s.name.trim().let { firstCharacter(it) }) }
            }
            is Sender.Unknown -> Box(
                Modifier.fillMaxSize().border(BorderStroke(2.dp, red), shape),
                contentAlignment = Alignment.Center,
            ) { Letter("?", red) }
            Sender.Anonymous -> Box(
                Modifier.fillMaxSize().padding(1.dp).drawBehind {
                    drawRoundRect(
                        outline,
                        cornerRadius = CornerRadius(8.dp.toPx()),
                        style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))),
                    )
                },
            )
        }
    }
}

@Composable
private fun Letter(t: String, color: Color = Color.Unspecified) {
    Text(t, color = color, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
}

private fun firstCharacter(s: String): String =
    if (s.isEmpty()) "" else s.substring(0, s.offsetByCodePoints(0, 1)).uppercase()
