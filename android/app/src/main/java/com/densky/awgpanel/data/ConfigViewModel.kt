package com.densky.awgpanel.data

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Fetches one client's config and keeps it until the screen that asked for it is closed. */
class ConfigViewModel(private val name: String, private val container: AppContainer) : ViewModel() {
    private val _config = MutableStateFlow<String?>(null)

    /** The config text, private key included. Null until it is loaded and again after [forget]. */
    val config: StateFlow<String?> = _config.asStateFlow()

    private val _error = MutableStateFlow<Throwable?>(null)
    val error: StateFlow<Throwable?> = _error.asStateFlow()

    private var loading = false

    /** Whether the screen that shows the config is still open. */
    private var wanted = false

    /** Fetches the config unless it is already there or on its way. Called on every entry to the screen. */
    fun load() = viewModelScope.launch {
        wanted = true
        if (loading || _config.value != null) return@launch
        loading = true
        _error.value = null
        try {
            val fetched = container.requireApi().config(name)
            // The screen may have been closed while the request was in flight: then nobody needs the text.
            if (wanted) _config.value = fetched
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (wanted) _error.value = e
        } finally {
            loading = false
        }
    }

    /** Drops the config from memory once nobody looks at it: it holds a private key. */
    fun forget() {
        wanted = false
        _config.value = null
    }
}
