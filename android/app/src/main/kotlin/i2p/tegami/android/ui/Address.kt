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

import android.content.ClipData
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.ByteMatrix
import com.google.zxing.qrcode.encoder.Encoder
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.Place
import i2p.tegami.android.R
import i2p.tegami.client.Status
import kotlinx.coroutines.launch

/** One of the user's addresses, to give to others: as a QR code (spec 4.3: the address alone) and as text. */
@Composable
fun AddressScreen(model: MainViewModel) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val mine = model.currentIdentity ?: return
    val title = stringResource(R.string.address_title)
    val copied = stringResource(R.string.copied)
    Scaffold(topBar = { BackBar(title, { model.back() }) }) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(mine.name, style = MaterialTheme.typography.titleLarge)
            // dark on white in the dark theme too: not every scanner reads the reverse
            Surface(Modifier.widthIn(max = 420.dp), MaterialTheme.shapes.medium, Color.White, Color(0xFF2B2622)) {
                Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    QrCode(mine.mailAddress, stringResource(R.string.address_qr))
                    SelectionContainer {
                        Text(mine.mailAddress, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (mine.elsewhere) {
                Text(stringResource(R.string.replace_elsewhere), color = MaterialTheme.colorScheme.error)
            }
            if (!mine.published) {
                Text(stringResource(R.string.address_publishing), color = MaterialTheme.colorScheme.error)
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    {
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(title, mine.mailAddress)))
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) { // later ones show it themselves
                                Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    Modifier.weight(1f),
                ) { Text(stringResource(R.string.copy)) }
                Button(
                    {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, mine.mailAddress)
                        context.startActivity(Intent.createChooser(send, null))
                    },
                    Modifier.weight(1f),
                ) { Text(stringResource(R.string.share)) }
            }
            Quiet(stringResource(R.string.address_text), Modifier.fillMaxWidth())
            TextButton({ model.openReserve() }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.reserve)) }
            TextButton({ model.openReplace() }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.replace)) }
            TryOut(model, Modifier.fillMaxWidth())
            TextButton({ model.go(Place.Unwanted) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.unwanted)) }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                TextButton({ model.go(Place.RenameAddress) }, Modifier.weight(1f)) {
                    Text(stringResource(R.string.contact_rename))
                }
                TextButton({ model.go(Place.DeleteAddress) }, Modifier.weight(1f)) {
                    Text(stringResource(R.string.address_delete), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
fun RenameAddressScreen(model: MainViewModel) {
    val mine = model.currentIdentity ?: return
    var name by rememberSaveable { mutableStateOf(mine.name) }
    Form(R.string.address_rename, model) {
        OutlinedTextField(
            name, { name = it.take(64); model.problem = null }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.identity_name)) },
            supportingText = { Text(stringResource(R.string.address_rename_note)) },
            singleLine = true,
        )
        ProblemText(model.problem)
        BigButton(stringResource(R.string.contact_save), !model.working && name.isNotBlank()) { model.renameAddress(name) }
    }
}

@Composable
fun DeleteAddressScreen(model: MainViewModel, s: Status) {
    val mine = model.currentIdentity ?: return
    var password by remember { mutableStateOf("") } // not saveable: it does not go into the state the system keeps
    fun delete() {
        model.deleteAddress(password)
        password = ""
    }
    Form(R.string.address_delete, model) {
        Text(stringResource(R.string.address_delete_title, mine.name), style = MaterialTheme.typography.titleLarge)
        SelectionContainer {
            Text(mine.mailAddress, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
        }
        Text(stringResource(R.string.address_delete_text))
        if (s.password) {
            PasswordField(password, { password = it; model.problem = null }, stringResource(R.string.password), last = true)
        }
        ProblemText(model.problem)
        BigButton(
            stringResource(if (model.working) R.string.working else R.string.address_delete),
            !model.working && (!s.password || password.isNotEmpty()), bad = true, onClick = ::delete,
        )
    }
}

/** The modules of a QR code, without the border. */
internal fun qrCode(text: String): ByteMatrix = Encoder.encode(text, ErrorCorrectionLevel.M).matrix

@Composable
internal fun QrCode(text: String, description: String) {
    val m = remember(text) { qrCode(text) }
    Canvas(
        Modifier.fillMaxWidth().aspectRatio(1f).semantics {
            role = Role.Image
            contentDescription = description
        },
    ) {
        // whole pixels, or hairlines show between the modules
        val module = (size.width / m.width).toInt().toFloat()
        val left = ((size.width - module * m.width) / 2).toInt().toFloat()
        for (y in 0 until m.height) {
            for (x in 0 until m.width) {
                if (m.get(x, y).toInt() == 1) {
                    drawRect(Color(0xFF2B2622), Offset(left + x * module, left + y * module), Size(module, module))
                }
            }
        }
    }
}
