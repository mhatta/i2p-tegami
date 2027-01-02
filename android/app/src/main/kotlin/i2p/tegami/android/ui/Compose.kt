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

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import i2p.tegami.android.Draft
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.Place
import i2p.tegami.android.R
import i2p.tegami.client.SentMail
import i2p.tegami.client.TegamiClient

@Composable
fun ComposeScreen(model: MainViewModel) {
    val d = model.draft ?: return
    val context = LocalContext.current
    var discarding by rememberSaveable { mutableStateOf(false) }
    var asking by rememberSaveable { mutableStateOf(false) }
    // places that the box below cannot take out
    val stay = d.attachments.filter { a -> d.found[a]?.let { it.location && !it.removable } == true }
    var copies by rememberSaveable { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(OpenMultipleDocuments()) { files ->
        if (files.isNotEmpty()) {
            model.attach(files, context.contentResolver)
        }
    }
    Scaffold(
        topBar = {
            BackBar(stringResource(R.string.write), { model.back() }) {
                IconButton({ pick.launch(arrayOf("*/*")) }, enabled = !model.working) {
                    Icon(painterResource(R.drawable.ic_attachment), stringResource(R.string.attach))
                }
                IconButton({ if (d.isBlank) model.discardDraft() else discarding = true }) {
                    Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.discard))
                }
                TextButton({ if (stay.isEmpty()) model.send() else asking = true }, enabled = !model.working && d.hasRecipient) {
                    Text(stringResource(R.string.send), fontWeight = FontWeight.Bold)
                }
            }
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ProblemText(model.problem)
            From(model, d)
            Recipients(model, d, SentMail.Kind.TO, R.string.to)
            if (copies || d.cc.isNotBlank() || d.bcc.isNotBlank()) {
                Recipients(model, d, SentMail.Kind.CC, R.string.cc)
                Recipients(model, d, SentMail.Kind.BCC, R.string.bcc)
                Quiet(stringResource(R.string.copies_note))
            } else {
                TextButton({ copies = true }) { Text(stringResource(R.string.copies)) }
            }
            if (SentMail.Kind.entries.any { k -> d.addresses(k).any { it.removeSuffix("@tegami") == TegamiClient.TEST_ADDRESS } }) {
                Quiet(stringResource(R.string.try_note))
            }
            OutlinedTextField(
                d.subject,
                { model.edit(d.copy(subject = it)) },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.subject)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
            )
            OutlinedTextField(
                d.text,
                { model.edit(d.copy(text = it)) },
                Modifier.fillMaxWidth().heightIn(min = 200.dp),
                label = { Text(stringResource(R.string.text)) },
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
            )
            Attached(model, d)
            Quiet(stringResource(R.string.send_note))
        }
    }
    if (asking) {
        Ask(
            stringResource(R.string.picture_ask), stringResource(R.string.picture_ask_text, stay.joinToString { it.name }),
            stringResource(R.string.send), stringResource(R.string.cancel),
            { asking = false; model.send() }, { asking = false }, bad = true,
        )
    }
    if (discarding) {
        Ask(
            stringResource(R.string.discard_title), stringResource(R.string.discard_text),
            stringResource(R.string.discard), stringResource(R.string.cancel),
            { discarding = false; model.discardDraft() }, { discarding = false }, bad = true,
        )
    }
}

/** Signed by which address, or by nobody. */
@Composable
private fun From(model: MainViewModel, d: Draft) {
    var open by remember { mutableStateOf(false) }
    val ids = model.identities.orEmpty()
    if (d.signed && ids.size > 1) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Quiet(stringResource(R.string.from))
            Box {
                TextButton({ open = true }) {
                    Text(ids.find { it.address == d.from }?.name.orEmpty())
                    Icon(painterResource(R.drawable.ic_expand), null, Modifier.padding(start = 4.dp))
                }
                DropdownMenu(open, { open = false }) {
                    ids.forEach { i -> DropdownMenuItem({ Text(i.name) }, { open = false; model.edit(d.copy(from = i.address)) }) }
                }
            }
        }
    }
    // the padding of the row is that of the screen already
    SwitchRow(
        stringResource(if (d.signed) R.string.signed else R.string.unsigned),
        stringResource(if (d.signed) R.string.signed_note else R.string.unsigned_note),
        d.signed,
        inset = 0.dp,
    ) { model.edit(d.copy(signed = it)) }
}

/** Those named under one header; several with commas. */
@Composable
private fun Recipients(model: MainViewModel, d: Draft, kind: SentMail.Kind, label: Int) {
    var open by remember { mutableStateOf(false) }
    val addresses = d.addresses(kind).map { it.removeSuffix("@tegami") }
    val names = model.names(addresses)
    val contacts = model.contacts.filterNot { it.old() }
    Box {
        OutlinedTextField(
            d.typed(kind),
            { t -> model.edit(d.typed(kind, t.trimStart().replace(SPACES, ","))) },
            Modifier.fillMaxWidth(),
            label = { Text(stringResource(label)) },
            supportingText = {
                Text(
                    when {
                        addresses.isEmpty() -> stringResource(R.string.to_note)
                        else -> {
                            val unknown = stringResource(R.string.unknown_sender)
                            addresses.joinToString { names[it] ?: unknown }
                        }
                    },
                )
            },
            trailingIcon = {
                Row {
                    if (contacts.isNotEmpty()) {
                        IconButton({ open = true }) {
                            Icon(painterResource(R.drawable.ic_contacts), stringResource(R.string.contacts))
                        }
                    }
                    IconButton({ model.go(Place.Scan(forDraft = true, kind = kind)) }) {
                        Icon(painterResource(R.drawable.ic_scan), stringResource(R.string.scan))
                    }
                }
            },
            maxLines = 6,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Email),
        )
        DropdownMenu(open, { open = false }, Modifier.align(Alignment.TopEnd)) {
            contacts.forEach { c ->
                DropdownMenuItem({ Text(c.name) }, { open = false; model.edit(d.plus(kind, c.address)) })
            }
        }
    }
}

private val SPACES = Regex("[\\s,]+")

@Composable
private fun Attached(model: MainViewModel, d: Draft) {
    val context = LocalContext.current
    d.attachments.forEach { a ->
        AttachmentRow(a.name, Formatter.formatShortFileSize(context, a.data.size.toLong())) {
            IconButton({ model.edit(d.copy(attachments = d.attachments - a)) }) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.remove, a.name))
            }
        }
    }
    if (d.lost.isNotEmpty()) {
        Text(
            stringResource(R.string.attachments_lost, d.lost.joinToString()),
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
        )
    }
    val found = d.attachments.mapNotNull { a -> d.found[a]?.let { a to it } }
    found.forEach { (a, f) ->
        val what = stringResource(if (f.location) R.string.picture_place else R.string.picture_other, a.name)
        Text(
            if (f.removable) what else what + " " + stringResource(R.string.picture_stays),
            color = if (f.location) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (found.any { (_, f) -> f.removable }) {
        Row(
            Modifier.fillMaxWidth().toggleable(d.clean, role = Role.Checkbox) { model.edit(d.copy(clean = it)) }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(d.clean, onCheckedChange = null)
            Text(stringResource(R.string.picture_clean), Modifier.padding(start = 12.dp))
        }
    }
}

@Composable
fun WaitingDraftDialog(model: MainViewModel) {
    Ask(
        stringResource(R.string.draft_title), stringResource(R.string.draft_text),
        stringResource(R.string.draft_drop), stringResource(R.string.write_on),
        { model.replaceDraft(true) }, { model.replaceDraft(false) }, close = { model.keepReading() },
    )
}
