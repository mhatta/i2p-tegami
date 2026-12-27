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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.Place
import i2p.tegami.android.R
import i2p.tegami.android.Sender
import i2p.tegami.android.shortAddress
import i2p.tegami.client.ContactEntry

@Composable
fun ContactsScreen(model: MainViewModel) {
    var deleting by remember { mutableStateOf<ContactEntry?>(null) }
    TabScreen(
        model,
        R.string.contacts,
        button = { MainAction(R.string.contact_new, R.drawable.ic_add) { model.go(Place.Contact(null, "")) } },
    ) {
        if (model.contacts.isEmpty()) {
            Empty(stringResource(R.string.contacts_empty), stringResource(R.string.contacts_empty_text))
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                items(model.contacts, { it.address }) { c -> Row(model, c) { deleting = c } }
            }
        }
    }
    deleting?.let { c ->
        Ask(
            stringResource(R.string.contact_delete_title, c.name), stringResource(R.string.contact_delete_text),
            stringResource(R.string.delete), stringResource(R.string.cancel),
            { deleting = null; model.deleteContact(c.address) }, { deleting = null }, bad = true,
        )
    }
}

@Composable
private fun Row(model: MainViewModel, c: ContactEntry, delete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Box {
        Row(
            Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SenderSeal(Sender.Known(c.name, c.address))
            Column {
                Text(c.name, style = MaterialTheme.typography.bodyLarge)
                Quiet(if (c.old()) stringResource(R.string.contact_old) else shortAddress(c.address))
            }
        }
        DropdownMenu(open, { open = false }) {
            if (!c.old()) {
                DropdownMenuItem({ Text(stringResource(R.string.write)) }, { open = false; model.writeTo(c.address) })
            }
            DropdownMenuItem(
                { Text(stringResource(R.string.contact_rename)) },
                { open = false; model.go(Place.Contact(c.address, c.name)) },
            )
            DropdownMenuItem(
                { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) },
                { open = false; delete() },
            )
        }
    }
}

/** Adds someone, by an address typed, pasted or taken from a mail, or renames them. */
@Composable
fun ContactScreen(model: MainViewModel, at: Place.Contact) {
    var name by rememberSaveable { mutableStateOf(at.name) }
    var typed by rememberSaveable { mutableStateOf("") }
    val address = at.address ?: typed
    val renaming = model.contacts.any { it.address == at.address }
    Scaffold(
        topBar = {
            BackBar(stringResource(if (renaming) R.string.contact_rename else R.string.add_contact), { model.back() })
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            if (!renaming) {
                Text(stringResource(R.string.add_contact_text))
            }
            OutlinedTextField(
                name, { name = it.take(64); model.problem = null }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.identity_name)) },
                supportingText = { Text(stringResource(R.string.contact_name_note)) },
                singleLine = true,
            )
            if (at.address == null) {
                OutlinedButton({ model.go(Place.Scan(forDraft = false, name)) }, Modifier.fillMaxWidth()) {
                    Icon(painterResource(R.drawable.ic_scan), null)
                    Text(stringResource(R.string.scan), Modifier.padding(start = 12.dp))
                }
                OutlinedTextField(
                    typed, { t -> typed = t.filterNot { it.isWhitespace() }; model.problem = null }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.address)) },
                    supportingText = { Text(stringResource(R.string.to_note)) },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Email),
                )
            } else {
                SelectionContainer {
                    Text(at.address + "@tegami", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                }
            }
            ProblemText(model.problem)
            BigButton(
                stringResource(R.string.contact_save),
                !model.working && name.isNotBlank() && address.isNotEmpty(),
            ) { model.saveContact(name, address) }
        }
    }
}
