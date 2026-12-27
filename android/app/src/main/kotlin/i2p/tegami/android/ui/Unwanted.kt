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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.R
import i2p.tegami.android.shortAddress
import i2p.tegami.client.TegamiClient

/** What strangers have to do to write to the address shown. */
@Composable
fun UnwantedScreen(model: MainViewModel) {
    val mine = model.currentIdentity ?: return
    val free = !model.working
    Scaffold(topBar = { BackBar(stringResource(R.string.unwanted), { model.back() }) }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            Text(mine.name, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
            Box(Modifier.padding(horizontal = 20.dp)) { ProblemText(model.problem) }
            SwitchRow(
                stringResource(R.string.take_anonymous), stringResource(R.string.take_anonymous_note), mine.anonymous, free,
                change = model::setAnonymous,
            )
            Heading(R.string.work)
            Quiet(stringResource(R.string.work_text), Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            Column(Modifier.selectableGroup()) {
                listOf(
                    Triple(TegamiClient.USUAL_WORK, R.string.work_usual, R.string.work_usual_note),
                    Triple(TegamiClient.USUAL_WORK + 2, R.string.work_more, R.string.work_more_note),
                    Triple(TegamiClient.MOST_WORK, R.string.work_most, R.string.work_most_note),
                ).forEach { (bits, name, note) ->
                    ChoiceRow(stringResource(name), stringResource(note), mine.work == bits, free) { model.setWork(bits) }
                }
            }
            Quiet(stringResource(R.string.work_note), Modifier.padding(20.dp))
        }
    }
}

/** The addresses whose mail is dropped. */
@Composable
fun BlockedScreen(model: MainViewModel) {
    Scaffold(topBar = { BackBar(stringResource(R.string.blocked), { model.back() }) }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Box(Modifier.padding(horizontal = 20.dp)) { ProblemText(model.problem) }
            if (model.blocked.isEmpty()) {
                Empty(stringResource(R.string.blocked_none), stringResource(R.string.blocked_text))
                return@Column
            }
            Quiet(stringResource(R.string.blocked_text), Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            val names = model.names(model.blocked)
            LazyColumn(Modifier.fillMaxSize()) {
                items(model.blocked, { it }) { a ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            names[a]?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                            Quiet(shortAddress(a))
                        }
                        TextButton({ model.block(a, false) }, enabled = !model.working) { Text(stringResource(R.string.unblock)) }
                    }
                }
            }
        }
    }
}
