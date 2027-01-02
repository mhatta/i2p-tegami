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

import android.Manifest
import android.os.Build
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import i2p.tegami.android.Mail
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.Mine
import i2p.tegami.android.Place
import i2p.tegami.android.R
import i2p.tegami.android.Sender
import i2p.tegami.android.shortAddress
import i2p.tegami.client.RelayMode
import i2p.tegami.client.Status
import i2p.tegami.core.MailClient

@Composable
fun InboxScreen(model: MainViewModel, s: Status) {
    TabScreen(
        model,
        R.string.inbox,
        actions = {
            if (model.search == null && !model.mails.isNullOrEmpty()) {
                IconButton({ model.search("") }) { Icon(painterResource(R.drawable.ic_search), stringResource(R.string.search)) }
            }
            if (model.trash.isNotEmpty()) {
                IconButton({ model.go(Place.Trash) }) { Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.trash)) }
            }
            IdentityMenu(model)
        },
        button = {
            if (!s.movedAway) MainAction(if (model.draft == null) R.string.write else R.string.write_on, R.drawable.ic_write) { model.write() }
        },
    ) {
        if (s.movedAway) MovedAway(model) else StatusLine(model, s)
        model.search?.let { SearchField(model, it) }
        if (model.currentIdentity?.elsewhere == true) {
            Text(
                stringResource(R.string.replace_elsewhere), Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (model.addressesChanged) {
            AddressesChanged(model)
        }
        if (model.reserveHint && !model.addressesChanged && !model.offerNotices && model.search == null) { // one thing at a time
            ReserveHint(model)
        }
        if (model.offerNotices) {
            OfferNotices(model)
        }
        if (model.search == null) {
            model.identities.orEmpty().filter { it.unread > 0 && it.address != model.current }.forEach { Elsewhere(it) { model.show(it.address) } }
            model.incoming.filter { it.stalled }.forEach { Stalled(model, it) }
            model.incoming.filter { !it.stalled }.forEach {
                Quiet(stringResource(R.string.incoming, it.have, it.of), Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            }
        }
        val mails = model.mails
        when {
            mails == null -> Waiting()
            mails.isEmpty() && !model.search.isNullOrBlank() ->
                Empty(stringResource(R.string.search_none), stringResource(R.string.search_none_text))
            mails.isEmpty() -> Empty(stringResource(R.string.inbox_empty), stringResource(R.string.inbox_empty_text)) {
                OutlinedButton({ model.go(Place.Address) }) { Text(stringResource(R.string.address_title)) }
                if (!s.movedAway) {
                    TryOut(model)
                }
            }
            // room below, so that the button does not cover the last one
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                items(mails, { it.summary.id() }) { m -> MailRow(m) { model.go(Place.Message(m.summary.id())) } }
            }
        }
    }
}

/** A mail to the address that answers, for those who have nobody to write to yet. */
@Composable
internal fun TryOut(model: MainViewModel, modifier: Modifier = Modifier) {
    val subject = stringResource(R.string.try_subject)
    val text = stringResource(R.string.try_text)
    TextButton({ model.tryOut(subject, text) }, modifier) { Text(stringResource(R.string.try_out)) }
}

/** Unread mail at another of the user's addresses: the notification does not say at which. */
@Composable
private fun Elsewhere(i: Mine, show: () -> Unit) {
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clickable(onClick = show),
        MaterialTheme.shapes.medium,
        MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Text(
            pluralStringResource(R.plurals.unread_at, i.unread, i.name, i.unread),
            Modifier.padding(horizontal = 16.dp, vertical = 14.dp), style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun SearchField(model: MainViewModel, words: String) {
    BackHandler { model.search(null) }
    OutlinedTextField(
        words, { model.search(it) },
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        label = { Text(stringResource(R.string.search)) },
        singleLine = true,
        trailingIcon = {
            IconButton({ model.search(null) }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.search_close)) }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
    )
}

/** The mail is used on another device now. */
@Composable
private fun MovedAway(model: MainViewModel) {
    var asking by rememberSaveable { mutableStateOf(false) }
    Surface(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        MaterialTheme.shapes.medium,
        MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 14.dp, end = 8.dp, bottom = 4.dp)) {
            Text(stringResource(R.string.moved_title), fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.moved_text), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium)
            FlowRow(Modifier.align(Alignment.End)) {
                TextButton({ model.go(Place.Backup) }) { Text(stringResource(R.string.moved_again)) }
                TextButton({ asking = true }, enabled = !model.working) { Text(stringResource(R.string.moved_undo)) }
            }
        }
    }
    if (asking) {
        Ask(
            stringResource(R.string.moved_undo_title), stringResource(R.string.moved_undo_text),
            stringResource(R.string.moved_undo), stringResource(R.string.cancel),
            { asking = false; model.useHereAgain() }, { asking = false },
        )
    }
}

/** After the update to 0.4.0, until the user says that they know. */
@Composable
private fun AddressesChanged(model: MainViewModel) {
    Surface(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        MaterialTheme.shapes.medium,
        MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 14.dp, end = 8.dp, bottom = 4.dp)) {
            Text(stringResource(R.string.addresses_changed), fontWeight = FontWeight.Bold)
            Text(
                stringResource(R.string.addresses_changed_text), Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(Modifier.align(Alignment.End)) {
                TextButton({ model.go(Place.Address) }) { Text(stringResource(R.string.address_title)) }
                TextButton({ model.addressesSeen() }) { Text(stringResource(R.string.addresses_changed_ok)) }
            }
        }
    }
}

/** Android asks before an app may show notifications; this says first what they are for. */
@Composable
private fun OfferNotices(model: MainViewModel) {
    val ask = rememberLauncherForActivityResult(RequestPermission()) { model.askedForNotices() }
    Surface(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        MaterialTheme.shapes.medium,
        MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 14.dp, end = 8.dp, bottom = 4.dp)) {
            Text(stringResource(R.string.notices_offer), style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.align(Alignment.End)) {
                TextButton({ model.askedForNotices() }) { Text(stringResource(R.string.notices_no)) }
                TextButton({
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        model.askedForNotices()
                    }
                }) { Text(stringResource(R.string.notices_yes)) }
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
                    { Text(if (i.unread > 0) stringResource(R.string.name_unread, i.name, i.unread) else i.name) },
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
        val r = s.relays
        val text = when {
            s.checking -> stringResource(R.string.checking)
            s.node == Status.NodeState.FAILED -> stringResource(R.string.status_failed)
            s.node == Status.NodeState.STARTING -> stringResource(R.string.status_starting)
            s.peers == 0 -> stringResource(R.string.status_no_peers)
            s.checkIncomplete -> stringResource(R.string.check_incomplete)
            r.inUse -> stringResource(R.string.status_relayed, r.known)
            r.mode == RelayMode.OFF -> stringResource(R.string.status_direct)
            r.mode == RelayMode.ALWAYS -> stringResource(R.string.status_waiting, r.known, r.needed)
            else -> stringResource(R.string.status_few, r.known, r.needed)
        }
        // what the relays are for, and the setting, are there
        val open = Modifier.weight(1f).clickable(onClickLabel = stringResource(R.string.status_open)) { model.go(Place.Privacy) }
        Column(open.padding(vertical = 10.dp)) {
            Quiet(text)
            model.currentIdentity?.let {
                Quiet(if (it.checked > 0) stringResource(R.string.last_checked, listTime(it.checked)) else stringResource(R.string.not_checked))
            }
        }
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
internal fun MailRow(m: Mail, onClick: () -> Unit) {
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
internal fun listTime(t: Long): String = DateUtils.getRelativeTimeSpanString(LocalContext.current, t).toString()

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

/** A long mail of which nothing came for hours. */
@Composable
private fun Stalled(model: MainViewModel, i: MailClient.Incoming) {
    var asking by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
        Quiet(stringResource(R.string.stalled, i.have, i.of))
        TextButton({ asking = true }, enabled = !model.working) { Text(stringResource(R.string.stalled_drop)) }
    }
    if (asking) {
        Ask(
            stringResource(R.string.stalled_drop_title), stringResource(R.string.stalled_drop_text),
            stringResource(R.string.stalled_drop), stringResource(R.string.cancel),
            onYes = { asking = false; model.dropIncoming(i.msid.toHex()) }, onNo = { asking = false }, bad = true,
        )
    }
}
