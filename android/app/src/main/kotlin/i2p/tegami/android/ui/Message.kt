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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.OpenMail
import i2p.tegami.android.Place
import i2p.tegami.android.R
import i2p.tegami.android.Sender
import i2p.tegami.client.Mime
import kotlinx.coroutines.launch

@Composable
fun MessageScreen(model: MainViewModel) {
    var deleting by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val open = model.open
    Scaffold(
        topBar = {
            BackBar(stringResource(R.string.message), { model.go(Place.Inbox) }) {
                IconButton({ deleting = true }, enabled = open != null) {
                    Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete))
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            ProblemText(model.problem)
            if (open != null) {
                Content(model, open, snackbar) { adding = true }
            } else if (model.problem == null) {
                Quiet(stringResource(R.string.working))
            }
        }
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
    val sender = open?.mail?.sender
    if (adding && sender is Sender.Unknown) {
        AddContactDialog(sender, { name -> adding = false; model.addContact(name, sender.address) }) { adding = false }
    }
}

@Composable
private fun Content(model: MainViewModel, open: OpenMail, snackbar: SnackbarHostState, add: () -> Unit) {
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
        }
    }
    when (val s = m.sender) {
        is Sender.Known -> {}
        Sender.Anonymous -> Quiet(stringResource(R.string.anonymous_text))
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
    SelectionContainer { Text(open.text, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge) }
    if (open.attachments.isNotEmpty()) {
        Attachments(model, open.attachments, snackbar)
    }
    if (m.sender is Sender.Unknown) {
        OutlinedButton(add, Modifier.fillMaxWidth()) { Text(stringResource(R.string.add_contact)) }
    }
}

@Composable
private fun Attachments(model: MainViewModel, all: List<Mime.AttachmentInfo>, snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saved = stringResource(R.string.attachment_saved)
    var index by rememberSaveable { mutableIntStateOf(0) }
    // the type the sender wrote is not passed on: the user opens the file, not this app
    val pick = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            model.saveAttachment(index, uri, context.contentResolver::openOutputStream) {
                scope.launch { snackbar.showSnackbar(saved) }
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        all.forEach { a ->
            Surface(border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), shape = MaterialTheme.shapes.medium) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(painterResource(R.drawable.ic_attachment), null)
                    Column(Modifier.weight(1f)) {
                        Text(a.name, style = MaterialTheme.typography.bodyMedium)
                        Quiet(Formatter.formatShortFileSize(context, a.size.toLong()))
                    }
                    TextButton({ index = a.index; pick.launch(a.name) }, enabled = !model.working) {
                        Text(stringResource(R.string.attachment_save))
                    }
                }
            }
        }
    }
}

@Composable
private fun AddContactDialog(s: Sender.Unknown, add: (String) -> Unit, close: () -> Unit) {
    // someone who goes by the name of a contact gets no name for free
    var name by rememberSaveable { mutableStateOf(if (s.posesAs) "" else s.claims.orEmpty()) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.add_contact)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.add_contact_text))
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.identity_name)) }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton({ add(name) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.add_contact)) }
        },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
    )
}
