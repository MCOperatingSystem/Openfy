// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** The colours of the MCOS apps. */
@Composable
fun OpenfyTheme(content: @Composable () -> Unit) {
    val colours = if (isSystemInDarkTheme()) darkColorScheme(
        primary = Color(0xFF4FB077), onPrimary = Color(0xFF0D1510), background = Color(0xFF1C221E), onBackground = Color(0xFFE8EEE8),
        surface = Color(0xFF1C221E), onSurface = Color(0xFFE8EEE8), onSurfaceVariant = Color(0xFF9AA89D), outline = Color(0xFF39433C),
        outlineVariant = Color(0xFF39433C), surfaceContainer = Color(0xFF262D28), surfaceContainerLow = Color(0xFF262D28),
        surfaceContainerHigh = Color(0xFF2D3831), surfaceContainerHighest = Color(0xFF2D3831), secondaryContainer = Color(0xFF2D3831),
        onSecondaryContainer = Color(0xFFE8EEE8), error = Color(0xFFF0958C))
    else lightColorScheme(
        primary = Color(0xFF2D7A4B), onPrimary = Color(0xFFFFFFFF), background = Color(0xFFF8FAF5), onBackground = Color(0xFF1D2A21),
        surface = Color(0xFFF8FAF5), onSurface = Color(0xFF1D2A21), onSurfaceVariant = Color(0xFF5F6D62), outline = Color(0xFFD7E0D3),
        outlineVariant = Color(0xFFD7E0D3), surfaceContainer = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFFFFFFF),
        surfaceContainerHigh = Color(0xFFE3ECDE), surfaceContainerHighest = Color(0xFFE3ECDE), secondaryContainer = Color(0xFFE3ECDE),
        onSecondaryContainer = Color(0xFF1D2A21), error = Color(0xFFA4342B))
    MaterialTheme(colorScheme = colours, content = content)
}
