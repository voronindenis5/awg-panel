package com.densky.awgpanel.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.densky.awgpanel.data.AppContainer
import com.densky.awgpanel.ui.about.AboutScreen
import com.densky.awgpanel.ui.clients.ClientsScreen
import com.densky.awgpanel.ui.config.ConfigScreen
import com.densky.awgpanel.ui.settings.SettingsScreen

private const val ROUTE_SETTINGS = "settings"
private const val ROUTE_CONFIG = "config/"
private const val ROUTE_ABOUT = "about"

/**
 * The screens of the app and the way between them: the list of clients is home, the settings and
 * a client's config are one step away from it, "about" one step past the settings.
 */
@Composable
fun AppRoot(container: AppContainer) {
    val configured by container.configured.collectAsStateWithLifecycle()
    if (configured == null) {
        // The encrypted storage is still being opened: nothing can be shown yet.
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val firstRun = configured == false
    var route by rememberSaveable { mutableStateOf<String?>(null) }

    // Back from the settings or a config returns to the list, from "about" — to the settings it
    // was opened from; on the first run there is nowhere to go.
    BackHandler(enabled = !firstRun && route != null) { route = if (route == ROUTE_ABOUT) ROUTE_SETTINGS else null }
    when {
        // Above "first run": the about screen must be reachable from the first run's settings too.
        route == ROUTE_ABOUT -> AboutScreen(onBack = { route = ROUTE_SETTINGS })
        route?.startsWith(ROUTE_CONFIG) == true ->
            ConfigScreen(container, name = route!!.removePrefix(ROUTE_CONFIG), onBack = { route = null })
        firstRun -> SettingsScreen(container, firstRun = true, onDone = {}, onOpenAbout = { route = ROUTE_ABOUT })
        route == ROUTE_SETTINGS ->
            SettingsScreen(container, firstRun = false, onDone = { route = null }, onOpenAbout = { route = ROUTE_ABOUT })
        else -> ClientsScreen(
            container,
            onOpenSettings = { route = ROUTE_SETTINGS },
            onOpenConfig = { name -> route = ROUTE_CONFIG + name },
        )
    }
}
