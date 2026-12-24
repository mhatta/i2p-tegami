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

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// the colours of the web interface
private val Light = lightColorScheme(
    primary = Color(0xFF5B4636),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDD1C0),
    onPrimaryContainer = Color(0xFF2B2622),
    secondary = Color(0xFF5B4636),
    secondaryContainer = Color(0xFFE0D5C5),
    onSecondaryContainer = Color(0xFF2B2622),
    tertiary = Color(0xFF2F6638),
    tertiaryContainer = Color(0xFFF7E9D2),
    onTertiaryContainer = Color(0xFF2B2622),
    background = Color(0xFFFAF8F4),
    onBackground = Color(0xFF2B2622),
    surface = Color(0xFFFAF8F4),
    onSurface = Color(0xFF2B2622),
    surfaceVariant = Color(0xFFF3EEE5),
    onSurfaceVariant = Color(0xFF5F564D),
    surfaceContainerLow = Color(0xFFF3EEE5),
    surfaceContainer = Color(0xFFF3EEE5),
    surfaceContainerHigh = Color(0xFFF3EEE5),
    surfaceContainerHighest = Color(0xFFEFE9DE),
    outline = Color(0xFF8F857A),
    outlineVariant = Color(0xFFE2DCD2),
    error = Color(0xFFB3402F),
    onError = Color.White,
)

private val Dark = darkColorScheme(
    primary = Color(0xFFC9A98C),
    onPrimary = Color(0xFF1D1A17),
    primaryContainer = Color(0xFF4A3D31),
    onPrimaryContainer = Color(0xFFECE6DD),
    secondary = Color(0xFFC9A98C),
    secondaryContainer = Color(0xFF4A3D31),
    onSecondaryContainer = Color(0xFFECE6DD),
    tertiary = Color(0xFF8CC497),
    tertiaryContainer = Color(0xFF4A3A1E),
    onTertiaryContainer = Color(0xFFECE6DD),
    background = Color(0xFF1D1A17),
    onBackground = Color(0xFFECE6DD),
    surface = Color(0xFF1D1A17),
    onSurface = Color(0xFFECE6DD),
    surfaceVariant = Color(0xFF26221E),
    onSurfaceVariant = Color(0xFFB9B0A5),
    surfaceContainerLow = Color(0xFF26221E),
    surfaceContainer = Color(0xFF26221E),
    surfaceContainerHigh = Color(0xFF2C2723),
    surfaceContainerHighest = Color(0xFF332D28),
    outline = Color(0xFF8B8074),
    outlineVariant = Color(0xFF3A342E),
    error = Color(0xFFE58572),
    onError = Color(0xFF1D1A17),
)

/** The red of the seal, on both grounds. */
val Seal = Color(0xFFB3402F)

@Composable
fun TegamiTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
