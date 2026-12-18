package com.densky.awgpanel.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush

@Composable
fun AwgPanelTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colors = if (darkTheme) DarkColors else LightColors
    // The web panel's page lies on a gradient that runs from the top left corner; so does the app.
    val sky = if (darkTheme) listOf(NightSky, NightSkyLight) else listOf(Paper, PaperShade)
    MaterialTheme(colorScheme = colors) {
        // The screens are transparent over the gradient, so no surface stands between them and
        // the theme to say what colour a text is: without this, an uncoloured text stays black
        // at night.
        CompositionLocalProvider(LocalContentColor provides colors.onBackground) {
            Box(Modifier.fillMaxSize().background(Brush.linearGradient(sky))) { content() }
        }
    }
}
