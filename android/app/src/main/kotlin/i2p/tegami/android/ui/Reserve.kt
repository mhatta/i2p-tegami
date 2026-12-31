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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.Place
import i2p.tegami.android.R
import i2p.tegami.android.Reserve
import i2p.tegami.client.Status
import i2p.tegami.client.TegamiClient

/**
 * The reserve key of an address, to write down: with it the signing key can be
 * replaced and the address kept. It is not to be copied or shared from here,
 * for a clipboard and other apps are no place for it.
 */
@Composable
fun ReserveScreen(model: MainViewModel, s: Status) {
    val mine = model.currentIdentity ?: return
    val r = model.reserve ?: return
    val context = LocalContext.current
    var password by remember { mutableStateOf("") } // not saveable: it does not go into the state the system keeps
    var forgetting by remember { mutableStateOf(false) }
    Form(R.string.reserve, model) {
        Text(mine.name, style = MaterialTheme.typography.titleLarge)
        val day = DateUtils.formatDateTime(context, mine.reserveCopied, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR)
        Text(
            when {
                !mine.reserveHere -> stringResource(R.string.reserve_only_copy, day)
                mine.reserveCopied > 0 -> stringResource(R.string.reserve_copied, day)
                else -> stringResource(R.string.reserve_none)
            },
            fontWeight = FontWeight.Bold,
        )
        if (mine.reserveHere && r.text == null) {
            Text(stringResource(R.string.reserve_text))
            Text(stringResource(R.string.reserve_look))
            if (s.password) {
                PasswordField(password, { password = it; model.problem = null }, stringResource(R.string.password), last = true)
            }
            BigButton(stringResource(R.string.reserve_show), !model.working && (!s.password || password.isNotEmpty())) {
                model.showReserve(password)
                password = ""
            }
        }
        r.text?.let { Copy(it, r.grouped, mine.mailAddress) }
        if (r.text != null || !mine.reserveHere || mine.reserveCopied > 0) {
            Text(stringResource(R.string.reserve_check_text))
            TypedCopy(model, r)
            BigButton(stringResource(R.string.reserve_check), !model.working && r.typed.isNotBlank()) { model.checkCopy(false) }
        }
        ProblemText(model.problem)
        when (r.result) {
            Reserve.Result.NONE -> {}
            Reserve.Result.RIGHT -> Done(R.string.reserve_right)
            Reserve.Result.FORGOTTEN -> Done(R.string.reserve_forgotten)
        }
        if (r.result == Reserve.Result.RIGHT && mine.reserveHere) {
            Quiet(stringResource(R.string.reserve_forget_note))
            TextButton({ forgetting = true }, Modifier.fillMaxWidth(), !model.working) {
                Text(stringResource(R.string.reserve_forget), color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (forgetting) {
        Ask(
            stringResource(R.string.reserve_forget_title), stringResource(R.string.reserve_forget_text),
            stringResource(R.string.reserve_forget_yes), stringResource(R.string.cancel),
            onYes = { forgetting = false; model.checkCopy(true) }, onNo = { forgetting = false }, bad = true,
        )
    }
}

@Composable
private fun Done(text: Int) {
    Text(stringResource(text), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, fontWeight = FontWeight.Bold)
}

@Composable
private fun Copy(text: String, grouped: String, address: String) {
    Surface(Modifier.widthIn(max = 420.dp), MaterialTheme.shapes.medium, Color.White, Color(0xFF2B2622)) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            QrCode(text, stringResource(R.string.reserve_qr))
            Text(grouped, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleMedium)
            Text(address, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }
    Text(stringResource(R.string.reserve_secret))
}

/** Where the user types their copy in, or scans it. */
@Composable
private fun TypedCopy(model: MainViewModel, r: Reserve) {
    OutlinedTextField(
        r.typed, model::typeCopy, Modifier.fillMaxWidth(),
        enabled = !model.working,
        label = { Text(stringResource(R.string.reserve_typed)) },
        textStyle = TextStyle(fontFamily = FontFamily.Monospace),
        // a keyboard must not learn it
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
        minLines = 3,
    )
    OutlinedButton({ model.go(Place.ScanCopy) }, Modifier.fillMaxWidth(), !model.working) { Text(stringResource(R.string.reserve_scan)) }
}

/** Replaces the signing key, after what may have been a theft. */
@Composable
fun ReplaceScreen(model: MainViewModel, s: Status) {
    val mine = model.currentIdentity ?: return
    val r = model.reserve ?: return
    val context = LocalContext.current
    var password by remember { mutableStateOf("") } // not saveable: it does not go into the state the system keeps
    var sure by remember { mutableStateOf(false) }
    Form(R.string.replace, model) {
        Text(mine.name, style = MaterialTheme.typography.titleLarge)
        if (mine.replaced > 0) {
            val day = DateUtils.formatDateTime(context, mine.replaced, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR)
            Quiet(stringResource(R.string.replace_when, day))
            OutlinedButton({ model.openTell() }, Modifier.fillMaxWidth(), !model.working) { Text(stringResource(R.string.replace_tell_open)) }
        }
        Text(stringResource(R.string.replace_text))
        Text(stringResource(R.string.replace_limits))
        if (!mine.reserveHere) {
            Text(stringResource(R.string.replace_copy_text))
            TypedCopy(model, r)
        }
        if (s.password) {
            PasswordField(password, { password = it; model.problem = null }, stringResource(R.string.password), last = true)
        }
        ProblemText(model.problem)
        BigButton(
            stringResource(if (model.working) R.string.replace_working else R.string.replace),
            !model.working && (mine.reserveHere || r.typed.isNotBlank()) && (!s.password || password.isNotEmpty()),
            bad = true,
        ) { sure = true }
    }
    if (sure) {
        Ask(
            stringResource(R.string.replace_title), stringResource(R.string.replace_sure),
            stringResource(R.string.replace), stringResource(R.string.cancel),
            onYes = { sure = false; model.replaceKey(password); password = "" }, onNo = { sure = false }, bad = true,
        )
    }
}

/** After a key was replaced: who gets a mail about it. Nobody is told unasked. */
@Composable
fun TellScreen(model: MainViewModel, people: List<TegamiClient.Correspondent>) {
    val first = stringResource(R.string.replace_mail_subject)
    val body = stringResource(R.string.replace_mail_text)
    var chosen by remember { mutableStateOf(people.filter { it.name() != null }.map { it.address() }.toSet()) }
    var subject by rememberSaveable { mutableStateOf(first) }
    var text by rememberSaveable { mutableStateOf(body) }
    Form(R.string.replace_tell_title, model) {
        Done(R.string.replace_done)
        if (people.isNotEmpty()) {
            Text(stringResource(R.string.replace_tell_text))
            for (p in people) {
                val on = p.address() in chosen
                Row(
                    Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox) {
                        chosen = if (it) chosen + p.address() else chosen - p.address()
                    }.heightIn(min = 48.dp),
                    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                ) {
                    Checkbox(on, null)
                    if (p.name() != null) {
                        Text(p.name())
                    } else {
                        Text(p.address(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            OutlinedTextField(
                subject, { subject = it.take(500) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.subject)) }, singleLine = true,
            )
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.text)) }, minLines = 4)
            ProblemText(model.problem)
            BigButton(stringResource(R.string.replace_tell), !model.working && chosen.isNotEmpty()) { model.tell(chosen, subject, text) }
        }
        TextButton({ model.back() }, Modifier.fillMaxWidth(), !model.working) {
            Text(stringResource(if (people.isEmpty()) R.string.ok else R.string.replace_tell_nobody))
        }
    }
}

/** Gets an address back when nothing but the copy of its reserve key is left. */
@Composable
fun RecoverScreen(model: MainViewModel) {
    val r = model.reserve ?: return
    var name by rememberSaveable { mutableStateOf("") }
    Form(R.string.recover, model) {
        Text(stringResource(R.string.recover_text))
        TypedCopy(model, r)
        val address = r.address
        if (address == null) {
            ProblemText(model.problem)
            BigButton(stringResource(R.string.reserve_check), !model.working && r.typed.isNotBlank()) { model.whoseCopy() }
        } else {
            Text(stringResource(R.string.recover_found), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, fontWeight = FontWeight.Bold)
            Text("$address@tegami", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.recover_limits))
            OutlinedTextField(
                name, { name = it.take(64) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.identity_name)) },
                supportingText = { Text(stringResource(R.string.identity_name_note)) }, singleLine = true,
            )
            ProblemText(model.problem)
            BigButton(
                stringResource(if (model.working) R.string.replace_working else R.string.recover_do),
                !model.working && name.isNotBlank(),
            ) { model.recover(name) }
        }
    }
}

/** Said once, when an address is a day old. */
@Composable
fun ReserveHint(model: MainViewModel) {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.reserve_hint), fontWeight = FontWeight.Bold)
        Quiet(stringResource(R.string.reserve_hint_text))
        OutlinedButton({ model.openReserve() }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.reserve)) }
        TextButton({ model.reserveHintSeen() }, Modifier.fillMaxWidth(), !model.working) { Text(stringResource(R.string.reserve_hint_ok)) }
    }
}
