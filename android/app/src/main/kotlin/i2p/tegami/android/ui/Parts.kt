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

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.Place
import i2p.tegami.android.Problem
import i2p.tegami.android.R

/** A screen of the first start: it scrolls, and keeps to a readable width on a tablet. */
@Composable
fun Page(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            content = content,
        )
    }
}

@Composable
fun Title(text: String) {
    Text(
        text,
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.Bold,
    )
}

@Composable
fun Quiet(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
}

@Composable
fun BigButton(text: String, enabled: Boolean = true, bad: Boolean = false, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Button(
        onClick,
        Modifier.fillMaxWidth().heightIn(min = 56.dp),
        enabled = enabled,
        colors = if (bad) ButtonDefaults.buttonColors(c.error, c.onError) else ButtonDefaults.buttonColors(),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
    ) { Text(text, style = MaterialTheme.typography.titleMedium) }
}

@Composable
fun ProblemText(p: Problem?) {
    if (p != null) {
        Text(
            text(p),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
fun PasswordField(value: String, onChange: (String) -> Unit, label: String, last: Boolean, done: () -> Unit = {}) {
    OutlinedTextField(
        value,
        onChange,
        Modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = if (last) ImeAction.Done else ImeAction.Next,
        ),
        keyboardActions = KeyboardActions(onDone = { done() }),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackBar(title: String, back: () -> Unit, actions: @Composable () -> Unit = {}) {
    TopAppBar(
        title = { Text(title, Modifier.semantics { heading() }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
            IconButton(back) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
        },
        actions = { actions() },
    )
}

/** A screen to fill in, with the way back at the top. */
@Composable
fun Form(title: Int, model: MainViewModel, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(topBar = { BackBar(stringResource(title), { model.back() }) }) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            content = content,
        )
    }
}

/** The four places at the bottom. */
@Composable
fun Tabs(model: MainViewModel) {
    NavigationBar {
        Tab(model, Place.Inbox, R.drawable.ic_inbox, R.string.inbox)
        Tab(model, Place.Sent, R.drawable.ic_sent, R.string.sent)
        Tab(model, Place.Contacts, R.drawable.ic_contacts, R.string.contacts)
        Tab(model, Place.Settings, R.drawable.ic_settings, R.string.settings)
    }
}

@Composable
private fun RowScope.Tab(model: MainViewModel, to: Place.Tab, icon: Int, label: Int) {
    NavigationBarItem(
        model.tab == to,
        { model.go(to) },
        icon = { Icon(painterResource(icon), null) },
        label = { Text(stringResource(label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
    )
}

/** A tab: its title, its content, the bar at the bottom. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TabScreen(
    model: MainViewModel,
    title: Int,
    actions: @Composable RowScope.() -> Unit = {},
    button: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(title), Modifier.semantics { heading() }, fontWeight = FontWeight.Bold) },
                actions = actions,
            )
        },
        bottomBar = { Tabs(model) },
        floatingActionButton = button,
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (model.problem != null) {
                Box(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) { ProblemText(model.problem) }
            }
            content()
        }
    }
}

/** What an empty list says instead. */
@Composable
fun Empty(title: String, text: String, button: @Composable () -> Unit = {}) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 72.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        button()
    }
}

/** A setting that is on or off; the whole row switches it. */
@Composable
fun SwitchRow(
    title: String,
    note: String,
    on: Boolean,
    enabled: Boolean = true,
    inset: Dp = 20.dp,
    change: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, enabled, Role.Switch, onValueChange = change).heightIn(min = 64.dp)
            .padding(horizontal = inset, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Quiet(note)
        }
        Switch(on, null, enabled = enabled)
    }
}

/** One of several choices. */
@Composable
fun ChoiceRow(title: String, note: String?, on: Boolean, enabled: Boolean = true, choose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(on, enabled, Role.RadioButton, onClick = choose).heightIn(min = 52.dp).padding(horizontal = 20.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(on, null, enabled = enabled)
        Column {
            Text(title)
            if (note != null) {
                Quiet(note)
            }
        }
    }
}

/** A question with two answers. */
@Composable
fun Ask(title: String, text: String, yes: String, no: String, onYes: () -> Unit, onNo: () -> Unit, close: () -> Unit = onNo, bad: Boolean = false) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onYes) { Text(yes, color = if (bad) MaterialTheme.colorScheme.error else Color.Unspecified) }
        },
        dismissButton = { TextButton(onNo) { Text(no) } },
    )
}

@Composable
fun AttachmentRow(name: String, size: String, action: @Composable () -> Unit) {
    Surface(border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), shape = MaterialTheme.shapes.medium) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_attachment), null)
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.bodyMedium)
                Quiet(size)
            }
            action()
        }
    }
}

/** The button for what a tab is mostly there for. */
@Composable
fun MainAction(text: Int, icon: Int, onClick: () -> Unit) {
    // the variant with slots for text and icon hides the text from screen readers
    ExtendedFloatingActionButton(onClick) {
        Icon(painterResource(icon), null)
        Text(stringResource(text), Modifier.padding(start = 12.dp))
    }
}
