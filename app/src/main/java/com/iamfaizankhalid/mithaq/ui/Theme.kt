package com.iamfaizankhalid.mithaq.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF1F5F5B),
    secondary = Color(0xFF4E6F6C),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8FD3CC),
    secondary = Color(0xFFB3CCC8),
)

@Composable
fun MithaqTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
