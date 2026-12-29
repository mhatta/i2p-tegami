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
import android.widget.Toast
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.unit.dp
import i2p.tegami.android.LongText
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.OpenMail
import i2p.tegami.android.Place
import i2p.tegami.android.R
import i2p.tegami.android.Sender
import i2p.tegami.android.shortAddress
import i2p.tegami.client.ContactEntry
import i2p.tegami.client.Mime
import i2p.tegami.client.Recipients
import i2p.tegami.core.HeaderFilter

@Composable
fun MessageScreen(model: MainViewModel) {
    var deleting by rememberSaveable { mutableStateOf(false) }
    var blocking by rememberSaveable { mutableStateOf<String?>(null) }
    // the quote of an answer to all that waits for a yes
    var revealing by rememberSaveable { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val open = model.open
    Scaffold(
        topBar = {
            BackBar(stringResource(R.string.message), { model.back() }) {
                val context = LocalContext.current
                fun say(what: Int) = Toast.makeText(context, what, Toast.LENGTH_SHORT).show()
                if (model.openIsTrash) {
                    TextButton({ model.putBackOpen { say(R.string.trash_put_back_done) } }, enabled = !model.working) {
                        Text(stringResource(R.string.trash_put_back))
                    }
                }
                IconButton(
                    { if (model.openIsTrash) deleting = true else model.deleteOpen { say(R.string.trash_done) } },
                    enabled = open != null && !model.working,
                ) {
                    Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete))
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (open != null && open.mail.sender != Sender.Anonymous && !ContactEntry.isOld(open.mail.summary.signer())) {
                val quote = stringResource(
                    R.string.quote,
                    when (val s = open.mail.sender) {
                        is Sender.Known -> s.name
                        is Sender.Unknown -> shortAddress(s.address)
                        Sender.Anonymous -> ""
                    },
                )
                Column(Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp)) {
                    // the sender chose them, and can name thousands
                    if (model.others(open).size in 1..<Recipients.MAX) {
                        TextButton({ if (open.blind) revealing = quote else model.reply(quote, all = true) }, Modifier.fillMaxWidth(), !model.working) {
                            Text(stringResource(R.string.reply_all))
                        }
                    }
                    BigButton(stringResource(R.string.reply), !model.working) {
                        model.reply(quote)
                    }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            ProblemText(model.problem)
            if (open != null) {
                Content(model, open, snackbar) { blocking = it }
            } else if (model.problem == null) {
                Quiet(stringResource(R.string.working))
            }
        }
    }
    revealing?.let { quote ->
        Ask(
            stringResource(R.string.blind_title), stringResource(R.string.blind_reply_text),
            stringResource(R.string.reply_all), stringResource(R.string.cancel),
            { revealing = null; model.reply(quote, all = true) }, { revealing = null },
        )
    }
    blocking?.let { address ->
        Ask(
            stringResource(R.string.block_title), stringResource(R.string.block_text),
            stringResource(R.string.block), stringResource(R.string.cancel),
            { blocking = null; model.block(address, true) }, { blocking = null }, bad = true,
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.delete_title)) },
            text = { Text(stringResource(R.string.delete_text)) },
            confirmButton = {
                TextButton({ deleting = false; model.deleteOpen() }) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton({ deleting = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun Content(model: MainViewModel, open: OpenMail, snackbar: SnackbarHostState, block: (String) -> Unit) {
    val context = LocalContext.current
    val m = open.mail
    Text(
        subject(m), Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        SenderSeal(m.sender)
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            val (name, address) = when (val s = m.sender) {
                is Sender.Known -> s.name to s.address
                is Sender.Unknown -> stringResource(R.string.unknown_sender) to s.address
                Sender.Anonymous -> stringResource(R.string.anonymous) to null
            }
            Text(name, fontWeight = FontWeight.Bold)
            if (address != null) {
                SelectionContainer {
                    Text(
                        "$address@tegami", fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            val time = DateUtils.formatDateTime(
                context, m.summary.received,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL,
            )
            Quiet(stringResource(R.string.to_at, model.currentIdentity?.name.orEmpty(), time))
            val others = model.others(open)
            if (others.isNotEmpty()) {
                val names = model.names(others.take(SHOWN))
                Quiet(stringResource(R.string.also_to, others.take(SHOWN).joinToString { names[it] ?: shortAddress(it) } + if (others.size > SHOWN) " + ${others.size - SHOWN}" else ""))
            }
        }
    }
    when (val s = m.sender) {
        is Sender.Known -> {}
        Sender.Anonymous -> {
            val u = open.unproven
            if (u == null) {
                Quiet(stringResource(R.string.anonymous_text))
            } else {
                Unproven(u, model.names(listOf(u.claimed().toString()))[u.claimed().toString()])
            }
        }
        is Sender.Unknown -> {
            val claims = s.claims
            if (claims != null && s.posesAs) {
                Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.poses_title, claims), fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.poses_text, claims), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            } else if (claims != null) {
                Quiet(stringResource(R.string.claims_text, claims))
            }
        }
    }
    val old = m.sender != Sender.Anonymous && ContactEntry.isOld(m.summary.signer())
    if (old) {
        Quiet(stringResource(R.string.sender_old))
    }
    if (open.blind) {
        Quiet(stringResource(R.string.blind_text))
    }
    val text = remember(open) { LongText.beginning(open.text) }
    SelectionContainer { Text(text, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge) }
    if (text.length < open.text.length) {
        OutlinedButton({ model.go(Place.Attached(Place.WHOLE_TEXT)) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.whole_text)) }
    }
    if (open.attachments.isNotEmpty()) {
        Attachments(model, open.attachments, snackbar)
    }
    val s = m.sender
    if (s is Sender.Unknown && !old) {
        // someone who goes by the name of a contact gets no name for free
        val name = if (s.posesAs) "" else s.claims.orEmpty()
        OutlinedButton({ model.go(Place.Contact(s.address, name, warn = true)) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.add_contact)) }
    }
    val signer = m.summary.signer()
    if (signer != null && !old && model.identities.orEmpty().none { it.has(signer) }) {
        if (signer in model.blocked) {
            Quiet(stringResource(R.string.blocked_note))
            TextButton({ model.block(signer, false) }, Modifier.fillMaxWidth(), !model.working) { Text(stringResource(R.string.unblock)) }
        } else {
            TextButton({ block(signer) }, Modifier.fillMaxWidth(), !model.working) {
                Text(stringResource(R.string.block), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** A mail that names a sender whose key does not prove it. */
@Composable
private fun Unproven(u: HeaderFilter.Unproven, name: String?) {
    val who = (name ?: stringResource(R.string.unknown_sender)) + " (" + shortAddress(u.claimed().toString()) + ")"
    val text = when (u.why()) {
        HeaderFilter.Why.OLD_KEY -> R.string.unproven_old_key
        HeaderFilter.Why.NO_CERTIFICATE -> R.string.unproven_no_certificate
    }
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.unproven_title), fontWeight = FontWeight.Bold)
            Text(stringResource(text, who), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** How many of the others that a mail went to are named. */
private const val SHOWN = 20

@Composable
private fun Attachments(model: MainViewModel, all: List<Mime.AttachmentInfo>, snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val save = rememberSaver(model, snackbar)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        all.forEach { a ->
            AttachmentRow(a.name, Formatter.formatShortFileSize(context, a.size.toLong())) {
                TextButton({ model.go(Place.Attached(a.index)) }, enabled = !model.working) {
                    Text(stringResource(R.string.attachment_open))
                }
                TextButton({ save(a) }, enabled = !model.working) {
                    Text(stringResource(R.string.attachment_save))
                }
            }
        }
    }
}
