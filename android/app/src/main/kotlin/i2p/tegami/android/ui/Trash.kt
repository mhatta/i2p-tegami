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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.Place
import i2p.tegami.android.R

/** Mail that was deleted, but not for good. */
@Composable
fun TrashScreen(model: MainViewModel) {
    var emptying by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        topBar = {
            BackBar(stringResource(R.string.trash), { model.back() }) {
                TextButton({ emptying = true }, enabled = !model.working && model.trash.isNotEmpty()) {
                    Text(
                        stringResource(R.string.trash_empty),
                        color = if (model.trash.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Box(Modifier.padding(horizontal = 20.dp)) { ProblemText(model.problem) }
            if (model.trash.isEmpty()) {
                Empty(stringResource(R.string.trash_none), stringResource(R.string.trash_text))
            } else {
                Quiet(stringResource(R.string.trash_text), Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                LazyColumn(Modifier.fillMaxSize()) {
                    items(model.trash, { it.summary.id() }) { m -> MailRow(m) { model.go(Place.Message(m.summary.id())) } }
                }
            }
        }
    }
    if (emptying) {
        Ask(
            stringResource(R.string.trash_empty_title), stringResource(R.string.trash_empty_text),
            stringResource(R.string.trash_empty), stringResource(R.string.cancel),
            { emptying = false; model.emptyTrash() }, { emptying = false }, bad = true,
        )
    }
}
