package com.densky.awgpanel.data

import android.content.Context
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * The few long-lived objects of the app: one HTTP client, the saved settings, and whether they are filled in.
 *
 * [prefs] is what the settings are kept in: encrypted on a phone, whatever a test finds convenient.
 */
class AppContainer(context: Context, private val prefs: PanelSettingsStore = PanelPreferences(context)) {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        // One `wg` call on the server may take up to 30 seconds, and an operation runs several of them.
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _configured = MutableStateFlow<Boolean?>(null)

    /** Null until the stored settings have been read; then whether there is enough to talk to the panel. */
    val configured: StateFlow<Boolean?> = _configured.asStateFlow()

    private val _settingsRevision = MutableStateFlow(0)

    /** Grows every time the settings are saved: whoever polls the panel starts over with the new ones. */
    val settingsRevision: StateFlow<Int> = _settingsRevision.asStateFlow()

    /** Reads the encrypted storage before the first screen needs it. */
    fun warmUp() {
        scope.launch { refreshConfigured() }
    }

    /** The API bound to the saved address and credentials; null while any of them is missing. */
    suspend fun api(): PanelApi? = withContext(Dispatchers.IO) {
        val settings = prefs.load()
        val address = PanelApi.parseAddress(settings.server)
        when {
            address == null || settings.login.isEmpty() || settings.password.isEmpty() -> null
            else -> PanelApi(http, address, settings.login, settings.password)
        }
    }

    /** The saved settings, for the settings screen. */
    suspend fun settings(): PanelSettings = withContext(Dispatchers.IO) { prefs.load() }

    /** Throws [PanelException.NotConfigured] while the settings are not filled in. */
    suspend fun requireApi(): PanelApi = api() ?: throw PanelException.NotConfigured()

    /** False when the storage did not take the settings. */
    suspend fun save(settings: PanelSettings): Boolean = withContext(Dispatchers.IO) {
        val stored = prefs.save(settings)
        if (stored) {
            _settingsRevision.value++
            refreshConfigured()
        }
        stored
    }

    private suspend fun refreshConfigured() {
        _configured.value = api() != null
    }
}
