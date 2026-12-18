package com.densky.awgpanel.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// The night colours are the web panel's own (awg_panel.py, the page's stylesheet).
val NightSky = Color(0xFF0B1220)
val NightSkyLight = Color(0xFF111C33)
val CardNight = Color(0xFF141F38)
val LineNight = Color(0xFF223252)
val Ink = Color(0xFFDBE4F3)
val InkDim = Color(0xFF7D8DB1)

val Paper = Color(0xFFF8FAFC)
val PaperShade = Color(0xFFE9EFF7)

val DarkColors = darkColorScheme(
    primary = Color(0xFF93C5FD),
    onPrimary = Color(0xFF003062),
    primaryContainer = Color(0xFF2563EB),
    onPrimaryContainer = Color(0xFFFFFFFF),
    secondary = Color(0xFF86EFAC),
    onSecondary = Color(0xFF00391A),
    secondaryContainer = Color(0xFF10331F),
    onSecondaryContainer = Color(0xFF86EFAC),
    tertiary = Color(0xFFFBBF24),
    onTertiary = Color(0xFF3A2A0B),
    tertiaryContainer = Color(0xFF3A2A0B),
    onTertiaryContainer = Color(0xFFFBBF24),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF5F1F2E),
    onErrorContainer = Color(0xFFFFDAD6),
    background = NightSky,
    onBackground = Ink,
    surface = Color(0xFF0F1A30),
    onSurface = Ink,
    surfaceVariant = CardNight,
    onSurfaceVariant = InkDim,
    outline = LineNight,
    outlineVariant = LineNight,
    surfaceContainerLowest = NightSky,
    surfaceContainerLow = NightSkyLight,
    surfaceContainer = CardNight,
    surfaceContainerHigh = Color(0xFF1A2745),
    surfaceContainerHighest = Color(0xFF223252),
)

val LightColors = lightColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD6E3FF),
    onPrimaryContainer = Color(0xFF0B3A9E),
    secondary = Color(0xFF16A34A),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDCFCE7),
    onSecondaryContainer = Color(0xFF14532D),
    tertiary = Color(0xFFA16207),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFEF3C7),
    onTertiaryContainer = Color(0xFF713F12),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Paper,
    onBackground = Color(0xFF0F1A30),
    surface = Paper,
    onSurface = Color(0xFF0F1A30),
    surfaceVariant = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFF94A3B8),
    outlineVariant = Color(0xFFCBD5E1),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF1F5F9),
    surfaceContainer = Color(0xFFEAF0F7),
    surfaceContainerHigh = Color(0xFFE2E8F0),
    surfaceContainerHighest = Color(0xFFD5DEEA),
)
