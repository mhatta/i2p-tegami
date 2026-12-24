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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.OpenMail
import i2p.tegami.android.Place
import i2p.tegami.android.R
import i2p.tegami.android.Sender
import i2p.tegami.android.shortAddress
import i2p.tegami.client.Mime
import kotlinx.coroutines.launch

@Composable
fun MessageScreen(model: MainViewModel) {
    var deleting by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val open = model.open
    Scaffold(
        topBar = {
            BackBar(stringResource(R.string.message), { model.back() }) {
                IconButton({ deleting = true }, enabled = open != null) {
                    Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete))
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (open != null && open.mail.sender != Sender.Anonymous) {
                val quote = stringResource(
                    R.string.quote,
                    when (val s = open.mail.sender) {
                        is Sender.Known -> s.name
                        is Sender.Unknown -> shortAddress(s.address)
                        Sender.Anonymous -> ""
                    },
                )
                Box(Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp)) {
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
                Content(model, open, snackbar)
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
}

@Composable
private fun Content(model: MainViewModel, open: OpenMail, snackbar: SnackbarHostState) {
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
    val s = m.sender
    if (s is Sender.Unknown) {
        // someone who goes by the name of a contact gets no name for free
        val name = if (s.posesAs) "" else s.claims.orEmpty()
        OutlinedButton({ model.go(Place.Contact(s.address, name, warn = true)) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.add_contact)) }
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
            AttachmentRow(a.name, Formatter.formatShortFileSize(context, a.size.toLong())) {
                TextButton({ index = a.index; pick.launch(a.name) }, enabled = !model.working) {
                    Text(stringResource(R.string.attachment_save))
                }
            }
        }
    }
}
