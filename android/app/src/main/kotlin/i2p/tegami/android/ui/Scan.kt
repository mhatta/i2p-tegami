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

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraUnavailableException
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.InitializationException
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import i2p.tegami.android.MainViewModel
import i2p.tegami.android.Qr
import i2p.tegami.android.R
import java.io.IOException
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Reads the address of someone from the QR code on their screen, or from a picture of it. */
@Composable
fun ScanScreen(model: MainViewModel) = Scanner(model, R.string.scan, R.string.scan_text, pictures = true) { text ->
    val address = Qr.address(text)
    when {
        Qr.isCopy(text) -> R.string.error_copy_secret
        address == null -> R.string.error_address
        else -> null.also { model.scanned(address) }
    }
}

/** Reads the copy of a reserve key from paper; not from a picture, for there should be none. */
@Composable
fun ScanCopyScreen(model: MainViewModel) = Scanner(model, R.string.reserve_scan, R.string.reserve_scan_text, pictures = false) { text ->
    if (Qr.isCopy(text)) null.also { model.scannedCopy(text) } else R.string.error_copy_bad
}

/** @param take what is done with the text of a code; returns what is wrong with it */
@Composable
private fun Scanner(model: MainViewModel, title: Int, note: Int, pictures: Boolean, take: (String) -> Int?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var allowed by remember { mutableStateOf(mayUseCamera(context)) }
    var refused by rememberSaveable { mutableStateOf(false) }
    var asked by rememberSaveable { mutableStateOf(false) }
    var wrong by remember { mutableStateOf<Int?>(null) }
    val ask = rememberLauncherForActivityResult(RequestPermission()) { yes ->
        allowed = yes
        refused = !yes
    }
    LifecycleResumeEffect(Unit) {
        allowed = mayUseCamera(context) // the user may come back from the settings of Android
        onPauseOrDispose {}
    }
    LaunchedEffect(Unit) {
        if (!allowed && !asked) {
            asked = true
            ask.launch(Manifest.permission.CAMERA)
        }
    }
    fun found(text: String) {
        wrong = take(text)
    }
    val pick = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val text = withContext(Dispatchers.IO) { picture(context, uri)?.let(Qr::read) }
                if (text == null) wrong = R.string.scan_none else found(text)
            }
        }
    }
    Scaffold(topBar = { BackBar(stringResource(title), { model.back() }) }) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp),
            Arrangement.spacedBy(16.dp),
            Alignment.CenterHorizontally,
        ) {
            if (allowed) {
                Text(stringResource(note))
                Camera(Modifier.weight(1f).fillMaxWidth(), ::found) { wrong = R.string.scan_no_camera }
            } else {
                Text(stringResource(R.string.scan_allow_text))
                BigButton(stringResource(R.string.scan_allow)) {
                    if (refused) { // Android may not ask again
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                        )
                    } else {
                        ask.launch(Manifest.permission.CAMERA)
                    }
                }
            }
            wrong?.let {
                Text(
                    stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (pictures) {
                OutlinedButton({ wrong = null; pick.launch(arrayOf("image/*")) }, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.scan_picture))
                }
            }
        }
    }
}

private fun mayUseCamera(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

/** What the camera sees, for as long as this is shown; [found] and [failed] are called on the main thread. */
@Composable
private fun Camera(modifier: Modifier, found: (String) -> Unit, failed: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var surface by remember { mutableStateOf<SurfaceRequest?>(null) }
    LaunchedEffect(owner) {
        try {
            look(context, owner, { surface = it }, found)
        } catch (_: InitializationException) {
            failed()
        } catch (_: CameraUnavailableException) {
            failed()
        } catch (_: IllegalArgumentException) { // no camera that can do this
            failed()
        }
    }
    Box(modifier) {
        surface?.let { CameraXViewfinder(it, Modifier.fillMaxSize()) }
    }
}

private suspend fun look(context: Context, owner: LifecycleOwner, show: (SurfaceRequest) -> Unit, found: (String) -> Unit) {
    val provider = ProcessCameraProvider.awaitInstance(context)
    val main = ContextCompat.getMainExecutor(context)
    val reader = Executors.newSingleThreadExecutor()
    val preview = Preview.Builder().build().apply { setSurfaceProvider { show(it) } }
    val analysis = ImageAnalysis.Builder()
        .setResolutionSelector(
            ResolutionSelector.Builder().setResolutionStrategy(
                ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
            ).build(),
        ).build()
    analysis.setAnalyzer(reader) { image ->
        image.use(::read)?.let { text -> main.execute { found(text) } }
    }
    val camera = listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA).firstOrNull(provider::hasCamera)
        ?: throw IllegalArgumentException("no camera")
    try {
        provider.bindToLifecycle(owner, camera, preview, analysis)
        awaitCancellation()
    } finally {
        provider.unbind(preview, analysis)
        analysis.clearAnalyzer()
        reader.shutdown()
    }
}

private fun read(image: ImageProxy): String? {
    val y = image.planes[0]
    val bytes = ByteArray(y.buffer.remaining()).also { y.buffer.get(it) }
    return Qr.read(bytes, y.rowStride, image.width, image.height)
}

/** A picture, made small enough for the memory. */
private fun picture(context: Context, uri: Uri): Bitmap? = try {
    fun <T> open(block: (java.io.InputStream) -> T): T? = context.contentResolver.openInputStream(uri)?.use(block)
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open { BitmapFactory.decodeStream(it, null, o) }
    o.inSampleSize = generateSequence(1) { it * 2 }.first { maxOf(o.outWidth, o.outHeight) / it <= 2_000 }
    o.inJustDecodeBounds = false
    open { BitmapFactory.decodeStream(it, null, o) }
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}
