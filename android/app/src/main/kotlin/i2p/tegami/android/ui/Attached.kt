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

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import i2p.tegami.android.Attachment
import i2p.tegami.android.LongText
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.Place
import i2p.tegami.android.R
import i2p.tegami.client.Mime
import kotlinx.coroutines.launch

/** Saves an attachment of the open mail to a place the user is asked for. */
@Composable
fun rememberSaver(model: MainViewModel, snackbar: SnackbarHostState): (Mime.AttachmentInfo) -> Unit {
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
    return { a -> index = a.index; pick.launch(a.name) }
}

/** An attachment of the open mail: pictures and text here, everything else in another app. */
@Composable
fun AttachmentScreen(model: MainViewModel, index: Int) {
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val save = rememberSaver(model, snackbar)
    var asking by rememberSaveable { mutableStateOf(false) }
    val info = model.open?.attachments?.find { it.index == index }
    Scaffold(
        topBar = { BackBar(info?.name ?: stringResource(R.string.message), { model.back() }) },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (index != Place.WHOLE_TEXT) Row(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
                Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton({ asking = true }, Modifier.weight(1f), enabled = info != null && !model.working) {
                    Text(stringResource(R.string.attachment_other_app))
                }
                Button({ info?.let(save) }, Modifier.weight(1f), enabled = info != null && !model.working) {
                    Text(stringResource(R.string.attachment_save))
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            ProblemText(model.problem)
            when (val a = model.attachment) {
                null -> if (model.problem == null) Waiting()
                is Attachment.Picture -> Picture(a)
                is Attachment.PlainText -> SelectionContainer(Modifier.fillMaxSize()) {
                    val blocks = remember(a) { LongText.blocks(a.text) }
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
                        items(blocks.size) {
                            Text(
                                blocks[it], Modifier.fillMaxWidth(),
                                fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
                is Attachment.Other -> Quiet(stringResource(R.string.attachment_cannot_show), Modifier.padding(20.dp))
            }
        }
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(R.string.attachment_other_app_title)) },
            text = { Text(stringResource(R.string.attachment_other_app_text)) },
            confirmButton = {
                TextButton({ asking = false; model.lendAttachment(index, context, context::startActivity) }) {
                    Text(stringResource(R.string.attachment_open))
                }
            },
            dismissButton = { TextButton({ asking = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** A picture, as large as fits; two fingers enlarge and move it. */
@Composable
private fun Picture(a: Attachment.Picture) {
    var scale by remember(a) { mutableFloatStateOf(1f) }
    var offset by remember(a) { mutableStateOf(Offset.Zero) }
    val fingers = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 8f)
        offset = if (scale == 1f) Offset.Zero else offset + pan * scale
    }
    Box(Modifier.fillMaxSize().clipToBounds().transformable(fingers)) {
        Image(
            remember(a) { a.bitmap.asImageBitmap() }, a.name,
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            },
            contentScale = ContentScale.Fit,
        )
    }
}
