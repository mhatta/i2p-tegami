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
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import i2p.tegami.android.LongText
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.Outgoing
import i2p.tegami.android.Place
import i2p.tegami.android.R
import i2p.tegami.android.shortAddress
import i2p.tegami.client.SentMail

@Composable
fun SentScreen(model: MainViewModel) {
    TabScreen(model, R.string.sent) {
        val sent = model.sent
        when {
            sent == null -> Waiting()
            sent.isEmpty() -> Empty(stringResource(R.string.sent_empty), stringResource(R.string.sent_empty_text)) {
                OutlinedButton({ model.write() }) { Text(stringResource(R.string.write)) }
            }
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(sent, { it.mail.id() }) { o -> Row(o) { model.go(Place.SentMessage(o.mail.id())) } }
            }
        }
    }
}

@Composable
private fun Row(o: Outgoing, onClick: () -> Unit) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Column(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                (o.name ?: shortAddress(o.mail.to())) + if (o.more > 0) " + ${o.more}" else "", Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                listTime(o.mail.time),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium,
            )
        }
        Text(
            subject(o.mail), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        State(o.mail)
    }
}

@Composable
private fun subject(m: SentMail) = m.subject?.takeIf { it.isNotBlank() } ?: stringResource(R.string.no_subject)

/** How far it got, and with several recipients to how many of them. */
@Composable
private fun State(m: SentMail) {
    val all = m.recipients.size
    val part = when {
        all == 1 -> ""
        m.state() == SentMail.State.SENDING -> " (${m.count(SentMail.State.SENT)}/$all)"
        m.state() == SentMail.State.FAILED -> " (${m.count(SentMail.State.FAILED)}/$all)"
        else -> ""
    }
    State(m.state(), null, m.error(), m.delivered(), m.watched(), part, m.recipients.singleOrNull()?.progress)
}

@Composable
private fun State(r: SentMail.Recipient) = State(r.state, r.due, r.error, r.delivered, r.watched, "", r.progress)

@Composable
private fun State(
    state: SentMail.State, due: Long?, error: String?, delivered: Long?, watched: Boolean, part: String, progress: SentMail.Progress?,
) {
    val c = MaterialTheme.colorScheme
    val (said, color) = when {
        due != null && due > System.currentTimeMillis() -> stringResource(R.string.state_due, listTime(due)) to c.onSurfaceVariant
        progress != null -> stringResource(R.string.state_sending_part, progress.stored, progress.of) to c.onSurfaceVariant
        state == SentMail.State.SENDING || state == SentMail.State.WAITING -> stringResource(R.string.state_sending) to c.onSurfaceVariant
        state == SentMail.State.FAILED && error == "cancelled" -> stringResource(R.string.state_cancelled) to c.onSurfaceVariant
        state == SentMail.State.FAILED -> stringResource(R.string.state_failed, error.orEmpty()) to c.error
        delivered != null -> stringResource(R.string.state_delivered) to c.tertiary
        watched -> stringResource(R.string.state_waiting) to c.onSurfaceVariant
        else -> stringResource(R.string.state_sent) to c.onSurfaceVariant
    }
    val text = said + part
    Text(text, color = color, style = MaterialTheme.typography.bodyMedium)
}

@Composable
fun SentMessageScreen(model: MainViewModel, id: String) {
    val context = LocalContext.current
    var deleting by rememberSaveable { mutableStateOf(false) }
    var stopping by rememberSaveable { mutableStateOf(false) }
    val o = model.sent?.find { it.mail.id() == id }
    val content = model.openSent
    Scaffold(
        topBar = {
            BackBar(stringResource(R.string.sent), { model.back() }) {
                IconButton({ deleting = true }, enabled = o != null && o.mail.count(SentMail.State.SENDING) == 0) {
                    Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete))
                }
            }
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            ProblemText(model.problem)
            if (o == null) {
                return@Column
            }
            val m = o.mail
            Text(
                subject(m), Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
            )
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                m.recipients.forEach { r ->
                    val name = o.names[r.address] ?: stringResource(R.string.unknown_sender)
                    Text(
                        when (r.kind) {
                            SentMail.Kind.TO -> stringResource(R.string.sent_to, name)
                            SentMail.Kind.CC -> stringResource(R.string.cc) + ": " + name
                            SentMail.Kind.BCC -> stringResource(R.string.bcc) + ": " + name
                        },
                        fontWeight = FontWeight.Bold,
                    )
                    SelectionContainer {
                        Text(
                            r.address + "@tegami", fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (o.more > 0) {
                        State(r)
                    }
                }
                val from = if (m.from == null) {
                    stringResource(R.string.anonymous)
                } else {
                    model.identities.orEmpty().find { it.address == m.from }?.name ?: shortAddress(m.from)
                }
                val time = DateUtils.formatDateTime(
                    context, m.time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL,
                )
                Quiet(stringResource(R.string.from_at, from, time))
                if (o.more == 0) {
                    State(m)
                }
            }
            if (m.state() == SentMail.State.FAILED && m.kept) {
                OutlinedButton({ model.sendAgain(id) }, enabled = !model.working) { Text(stringResource(R.string.send_again)) }
            }
            if (m.state() == SentMail.State.SENDING) {
                OutlinedButton({ stopping = true }, enabled = !model.working) { Text(stringResource(R.string.stop_sending)) }
            }
            if (content != null) {
                if (content.text == null) {
                    Quiet(stringResource(R.string.sent_not_kept))
                } else {
                    SelectionContainer { Text(LongText.beginning(content.text), style = MaterialTheme.typography.bodyLarge) }
                    content.attachments.forEach { a ->
                        AttachmentRow(a.name, Formatter.formatShortFileSize(context, a.size.toLong())) {}
                    }
                }
            }
        }
    }
    if (stopping) {
        Ask(
            stringResource(R.string.stop_sending_title), stringResource(R.string.stop_sending_text),
            stringResource(R.string.stop_sending), stringResource(R.string.cancel),
            { stopping = false; model.cancelSending(id) }, { stopping = false }, bad = true,
        )
    }
    if (deleting) {
        Ask(
            stringResource(R.string.delete_title),
            stringResource(if ((o?.mail?.count(SentMail.State.WAITING) ?: 0) > 0) R.string.delete_waiting_text else R.string.delete_sent_text),
            stringResource(R.string.delete), stringResource(R.string.cancel),
            { deleting = false; model.deleteSent(id) }, { deleting = false }, bad = true,
        )
    }
}
