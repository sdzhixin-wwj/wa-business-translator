package com.wabiz.translator.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val WhatsAppDeepGreen = Color(0xFF075E54)
val WhatsAppTeal = Color(0xFF128C7E)
val WhatsAppBrightGreen = Color(0xFF25D366)
val WhatsAppSoftMint = Color(0xFFE7F8EE)

private val LightColors = lightColorScheme(
    primary = WhatsAppTeal,
    onPrimary = Color.White,
    primaryContainer = WhatsAppSoftMint,
    onPrimaryContainer = WhatsAppDeepGreen,
    secondary = WhatsAppDeepGreen,
    onSecondary = Color.White,
    tertiary = WhatsAppBrightGreen,
    background = Color(0xFFF5F7F6),
    surface = Color.White,
    surfaceVariant = Color(0xFFEDF2EF),
    onSurface = Color(0xFF14211C),
    onSurfaceVariant = Color(0xFF4F615A)
)

private val DarkColors = darkColorScheme(
    primary = WhatsAppBrightGreen,
    onPrimary = Color(0xFF04291A),
    primaryContainer = Color(0xFF0D3D35),
    onPrimaryContainer = Color(0xFFC8F7D6),
    secondary = Color(0xFF66C9B8),
    onSecondary = Color(0xFF042B26),
    background = Color(0xFF0E1619),
    surface = Color(0xFF152024),
    surfaceVariant = Color(0xFF1F2E34),
    onSurface = Color(0xFFEAF2EE),
    onSurfaceVariant = Color(0xFF9FB2AB)
)

@Composable
fun WABizTranslatorTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}
