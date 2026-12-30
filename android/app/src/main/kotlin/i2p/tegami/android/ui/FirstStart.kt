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

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import i2p.tegami.android.ClientHost
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.Problem
import i2p.tegami.android.R
import i2p.tegami.client.Status

private enum class Router(val label: Int, val note: Int, val how: Int, val packages: List<String>) {
    I2P(
        R.string.router_i2p, R.string.router_i2p_note, R.string.router_i2p_how,
        listOf("net.i2p.android", "net.i2p.android.router", "net.i2p.android.donate"),
    ),
    I2PD(R.string.router_i2pd, R.string.router_i2pd_note, R.string.router_i2pd_how, listOf("org.purplei2p.i2pd")),
    ;

    /** The way into the app, if it is installed. */
    fun launch(c: Context) = packages.firstNotNullOfOrNull { c.packageManager.getLaunchIntentForPackage(it) }
}

/** For a text button in line with the text above it. */
private val flush = PaddingValues(vertical = 8.dp)

@Composable
fun RouterScreen(model: MainViewModel, s: Status) {
    val context = LocalContext.current
    var choice by rememberSaveable { mutableStateOf(Router.I2P) }
    var custom by rememberSaveable { mutableStateOf(false) }
    val connected = s.node == Status.NodeState.RUNNING
    Page {
        Image(painterResource(R.drawable.ic_tegami), null, Modifier.size(80.dp, 60.dp))
        Title(stringResource(if (connected) R.string.router_title_connected else R.string.router_title))
        Text(stringResource(if (connected) R.string.router_text_connected else R.string.router_text))
        if (!connected) {
            Text(stringResource(R.string.router_which), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Router.entries.forEach { r ->
                    RouterChoice(stringResource(r.label), stringResource(r.note), r == choice) { choice = r }
                }
            }
            Quiet(stringResource(choice.how))
            choice.launch(context)?.let { intent ->
                OutlinedButton({ context.startActivity(intent) }) {
                    Text(stringResource(R.string.router_open, stringResource(choice.label)))
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (s.node!!) {
                Status.NodeState.RUNNING -> {
                    Icon(painterResource(R.drawable.ic_done), null, tint = MaterialTheme.colorScheme.tertiary)
                    Text(stringResource(R.string.router_connected, model.routerAddress))
                }
                Status.NodeState.STARTING -> {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.router_connecting, model.routerAddress))
                }
                Status.NodeState.FAILED ->
                    Text(stringResource(R.string.router_failed, model.routerAddress), color = MaterialTheme.colorScheme.error)
            }
        }
        if (s.node == Status.NodeState.FAILED) {
            BigButton(stringResource(R.string.router_retry), !model.working) { model.connectNow() }
        }
        if (connected) {
            BigButton(stringResource(R.string.next), !model.working) { model.routerDone() }
        } else {
            Column {
                TextButton({ custom = true }, contentPadding = flush) { Text(stringResource(R.string.router_custom)) }
                TextButton({ model.routerDone() }, contentPadding = flush) { Text(stringResource(R.string.router_later)) }
            }
        }
    }
    if (custom) {
        RouterAddressDialog(model) { custom = false }
    }
}

@Composable
private fun RouterChoice(name: String, note: String, selected: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(
        Modifier.selectable(selected, role = Role.RadioButton, onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = if (selected) c.surfaceVariant else c.surface,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) c.primary else c.outline),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected, null)
            Column {
                Text(name, fontWeight = FontWeight.Bold)
                Quiet(note)
            }
        }
    }
}

@Composable
internal fun RouterAddressDialog(model: MainViewModel, close: () -> Unit) {
    var address by rememberSaveable { mutableStateOf(model.routerAddress) }
    var bad by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.router_custom)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    address,
                    { address = it; bad = false },
                    label = { Text(stringResource(R.string.router_address)) },
                    singleLine = true,
                    isError = bad,
                    supportingText = if (bad) ({ Text(stringResource(R.string.router_address_bad)) }) else null,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                )
                Quiet(stringResource(R.string.router_remote))
            }
        },
        confirmButton = {
            TextButton({
                if (ClientHost.isAddress(address)) {
                    model.setRouter(address)
                    close()
                } else {
                    bad = true
                }
            }) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun PasswordScreen(model: MainViewModel) {
    var restoring by rememberSaveable { mutableStateOf(false) }
    if (restoring) {
        RestoreScreen(model) { restoring = false }
        return
    }
    // not saveable: a password does not go into the state the system keeps
    var one by remember { mutableStateOf("") }
    var two by remember { mutableStateOf("") }
    var differs by remember { mutableStateOf(false) }
    var without by rememberSaveable { mutableStateOf(false) }
    fun set() {
        differs = one != two
        if (!differs) {
            model.setPassword(one)
        }
    }
    Page {
        Title(stringResource(R.string.password_title))
        PasswordField(one, { one = it; differs = false }, stringResource(R.string.password), last = false)
        PasswordField(two, { two = it; differs = false }, stringResource(R.string.password_again), last = true, ::set)
        if (differs) {
            Text(stringResource(R.string.password_differs), color = MaterialTheme.colorScheme.error)
        }
        ProblemText(model.problem)
        Quiet(stringResource(R.string.password_rule))
        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.hides_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Labelled(R.string.hides_yes, R.string.hides_yes_text)
                Labelled(R.string.hides_no, R.string.hides_no_text)
            }
        }
        BigButton(
            stringResource(if (model.working) R.string.working else R.string.password_set),
            !model.working && one.isNotEmpty() && two.isNotEmpty(),
            onClick = ::set,
        )
        TextButton({ without = true }, Modifier.fillMaxWidth(), enabled = !model.working) {
            Text(stringResource(R.string.password_none))
        }
        TextButton({ model.problem = null; restoring = true }, Modifier.fillMaxWidth(), enabled = !model.working) {
            Text(stringResource(R.string.restore))
        }
    }
    if (without) {
        AlertDialog(
            onDismissRequest = { without = false },
            title = { Text(stringResource(R.string.password_none_title)) },
            text = { Text(stringResource(R.string.password_none_text)) },
            confirmButton = {
                TextButton({ without = false; model.goWithoutPassword() }) { Text(stringResource(R.string.password_none_go)) }
            },
            dismissButton = { TextButton({ without = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** Another password for the open store, its first one, or none. */
@Composable
fun ChangePasswordScreen(model: MainViewModel, s: Status) {
    val context = LocalContext.current
    var old by remember { mutableStateOf("") } // not saveable, as above
    var one by remember { mutableStateOf("") }
    var two by remember { mutableStateOf("") }
    var differs by remember { mutableStateOf(false) }
    var without by rememberSaveable { mutableStateOf(false) }
    val had = rememberSaveable { s.password } // it changes before the screen closes
    fun edited() {
        differs = false
        model.problem = null
    }
    fun say(what: Int) = Toast.makeText(context, what, Toast.LENGTH_SHORT).show()
    fun set() {
        differs = one != two
        if (!differs) {
            model.changePassword(old, one) { say(R.string.password_changed) }
        }
    }
    Form(if (had) R.string.set_password_change else R.string.set_password_first, model) {
        if (had) {
            PasswordField(old, { old = it; edited() }, stringResource(R.string.password_old), last = false)
        }
        PasswordField(one, { one = it; edited() }, stringResource(R.string.password_new), last = false)
        PasswordField(two, { two = it; edited() }, stringResource(R.string.password_again), last = true, ::set)
        if (differs) {
            Text(stringResource(R.string.password_differs), color = MaterialTheme.colorScheme.error)
        }
        ProblemText(model.problem)
        Quiet(stringResource(R.string.password_rule))
        Quiet(stringResource(R.string.password_change_note))
        BigButton(
            stringResource(if (model.working) R.string.working else R.string.password_set),
            !model.working && (!had || old.isNotEmpty()) && one.isNotEmpty() && two.isNotEmpty(),
            onClick = ::set,
        )
        if (had) {
            TextButton({ without = true }, Modifier.fillMaxWidth(), enabled = !model.working && old.isNotEmpty()) {
                Text(stringResource(R.string.password_none))
            }
        }
    }
    if (without) {
        Ask(
            stringResource(R.string.password_none_title), stringResource(R.string.password_none_text),
            stringResource(R.string.password_none_go), stringResource(R.string.cancel),
            { without = false; model.removePassword(old) { say(R.string.password_removed) } }, { without = false },
        )
    }
}

@Composable
private fun Labelled(label: Int, text: Int) {
    val l = stringResource(label)
    val t = stringResource(text)
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(l) }
            append("\u2003")
            append(t)
        },
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
fun UnlockScreen(model: MainViewModel, s: Status) {
    var password by remember { mutableStateOf("") }
    fun open() {
        model.unlock(password)
        password = ""
    }
    Page {
        Image(painterResource(R.drawable.ic_tegami), null, Modifier.size(80.dp, 60.dp))
        Title(stringResource(R.string.unlock_title))
        if (s.password) {
            Quiet(stringResource(R.string.unlock_text))
            PasswordField(password, { password = it }, stringResource(R.string.password), last = true, ::open)
            ProblemText(model.problem)
            BigButton(
                stringResource(if (model.working) R.string.working else R.string.unlock),
                !model.working && password.isNotEmpty(),
                onClick = ::open,
            )
        } else {
            ProblemText(model.problem)
            if (model.problem == Problem.KeyFailed) {
                BigButton(stringResource(R.string.router_retry), !model.working) { model.problem = null }
            }
        }
    }
}

@Composable
fun NewIdentityScreen(model: MainViewModel, back: (() -> Unit)?) {
    var name by rememberSaveable { mutableStateOf("") }
    Page {
        Title(stringResource(R.string.identity_title))
        Text(stringResource(R.string.identity_text))
        OutlinedTextField(
            name,
            { name = it.take(64) },
            Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.identity_name)) },
            supportingText = { Text(stringResource(R.string.identity_name_note)) },
            singleLine = true,
        )
        ProblemText(model.problem)
        BigButton(
            stringResource(if (model.working) R.string.working else R.string.identity_make),
            !model.working && name.isNotBlank(),
        ) { model.createIdentity(name) }
        TextButton({ model.openRecover() }, enabled = !model.working) { Text(stringResource(R.string.recover)) }
        if (back != null) {
            TextButton(back) { Text(stringResource(R.string.cancel)) }
        }
    }
}
