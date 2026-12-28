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

import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.res.stringResource
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.R
import i2p.tegami.client.Status
import java.time.LocalDate

/** Everything in one file: to keep, or to go on with another device. */
@Composable
fun BackupScreen(model: MainViewModel, s: Status) {
    val context = LocalContext.current
    var one by remember { mutableStateOf("") } // not saveable: a password does not go into the state the system keeps
    var two by remember { mutableStateOf("") }
    var differs by remember { mutableStateOf(false) }
    var moving by rememberSaveable { mutableStateOf(false) }
    var asking by rememberSaveable { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            val move = moving
            model.backup(
                one, move, context.cacheDir,
                to = { context.contentResolver.openOutputStream(uri) },
                remove = { DocumentsContract.deleteDocument(context.contentResolver, uri) },
            ) {
                Toast.makeText(context, if (move) R.string.move_saved else R.string.backup_saved, Toast.LENGTH_LONG).show()
                model.back()
            }
        }
    }
    fun save(move: Boolean) {
        differs = !s.password && one != two
        if (!differs) {
            moving = move
            model.checkBackupPassword(one) { pick.launch("tegami-${LocalDate.now()}.tgbk") }
        }
    }
    val free = !model.working && one.isNotEmpty() && (s.password || two.isNotEmpty())
    Form(R.string.backup, model) {
        Text(stringResource(R.string.backup_text))
        Quiet(stringResource(if (s.password) R.string.backup_password else R.string.backup_password_new))
        PasswordField(one, { one = it; differs = false; model.problem = null }, stringResource(R.string.password), last = s.password)
        if (!s.password) {
            PasswordField(two, { two = it; differs = false }, stringResource(R.string.password_again), last = true)
        }
        if (differs) {
            Text(stringResource(R.string.password_differs), color = MaterialTheme.colorScheme.error)
        }
        ProblemText(model.problem)
        BigButton(stringResource(if (model.working) R.string.working else R.string.backup_save), free) { save(s.movedAway) }
        if (!s.movedAway) {
            Text(stringResource(R.string.move_text))
            OutlinedButton({ asking = true }, Modifier.fillMaxWidth(), enabled = free) { Text(stringResource(R.string.move_save)) }
        }
    }
    if (asking) {
        Ask(
            stringResource(R.string.move_title), stringResource(R.string.move_ask),
            stringResource(R.string.move_save), stringResource(R.string.cancel),
            { asking = false; save(true) }, { asking = false },
        )
    }
}

/** Instead of a new store at the first start: one made of a backup. */
@Composable
fun RestoreScreen(model: MainViewModel, back: () -> Unit) {
    val context = LocalContext.current
    var password by remember { mutableStateOf("") }
    var file by rememberSaveable { mutableStateOf<Uri?>(null) }
    // no type of its own: file managers know the ending only as "some file"
    val pick = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) {
            file = uri
            model.problem = null
        }
    }
    fun leave() {
        model.problem = null
        back()
    }
    fun restore() {
        val from = file ?: return
        model.restore(password) { context.contentResolver.openInputStream(from) }
    }
    BackHandler { leave() }
    Page {
        Title(stringResource(R.string.restore))
        Text(stringResource(R.string.restore_text))
        OutlinedButton({ pick.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth(), enabled = !model.working) {
            Text(file?.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: stringResource(R.string.restore_file))
        }
        PasswordField(password, { password = it; model.problem = null }, stringResource(R.string.restore_password), last = true, ::restore)
        Quiet(stringResource(R.string.restore_password_note))
        ProblemText(model.problem)
        BigButton(
            stringResource(if (model.working) R.string.working else R.string.restore_go),
            !model.working && file != null && password.isNotEmpty(),
            onClick = ::restore,
        )
        TextButton(::leave, Modifier.fillMaxWidth(), enabled = !model.working) { Text(stringResource(R.string.cancel)) }
    }
}
