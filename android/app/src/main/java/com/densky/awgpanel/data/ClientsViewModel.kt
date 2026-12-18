package com.densky.awgpanel.data

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.densky.awgpanel.util.Accent
import com.densky.awgpanel.util.ActiveColours
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How often the clients' state is asked for: the panel counts speeds between two such polls. */
const val POLL_MS = 3_000L

/** The traffic is asked for on every fifth poll, i.e. every 15 seconds as on the page. */
private const val TRAFFIC_EVERY = 5

/** Polling stops this long after the last screen stopped watching, and starts over when one returns. */
private const val STOP_AFTER_MS = 5_000L

private val LOOPBACK = setOf("127.0.0.1", "localhost", "::1")

data class ClientsState(
    val loading: Boolean = false,
    val clients: List<Client> = emptyList(),
    val traffic: Traffic? = null,
    /** What went wrong in the latest poll. The list is the last good one and stays on the screen. */
    val error: Throwable? = null,
    /** Highlight colours of the clients that transfer data right now, by name. */
    val colours: Map<String, Accent> = emptyMap(),
    /** When the list was last refreshed successfully. */
    val updated: Long? = null,
    /** The panel sits at 127.0.0.1: the demo server over adb reverse, which needs no VPN. */
    val loopback: Boolean = false,
)

/** A failure of the request itself. Cancelling the coroutine is not a failure and passes through. */
private inline fun <T> attempt(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

@OptIn(ExperimentalCoroutinesApi::class)
class ClientsViewModel(private val container: AppContainer) : ViewModel() {
    private val busy = MutableStateFlow(false)
    private val messages = Channel<String>(Channel.BUFFERED)
    private val refreshNow = Channel<Unit>(Channel.CONFLATED)
    private val colours = ActiveColours()

    val state: StateFlow<ClientsState> = container.settingsRevision
        .flatMapLatest { watch().catch { e -> emit(ClientsState(loading = false, error = e)) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), ClientsState(loading = true))

    /** An operation is running: the other buttons wait for it, the panel applies them one by one. */
    val isBusy: StateFlow<Boolean> = busy.asStateFlow()

    private val _statsCollapsed = MutableStateFlow(false)

    /**
     * Whether the traffic tiles are folded up into their one line. Kept here, and not on the
     * screen, so that the fold survives the way to a client's config and back.
     */
    val statsCollapsed: StateFlow<Boolean> = _statsCollapsed.asStateFlow()

    fun toggleStats() {
        _statsCollapsed.value = !_statsCollapsed.value
    }

    /** Snackbar texts: the outcomes of actions and the panel's own refusals. */
    val events: Flow<String> = messages.receiveAsFlow()

    private fun watch(): Flow<ClientsState> = flow {
        val api = container.api() ?: throw PanelException.NotConfigured()
        var last: List<Client> = emptyList()
        var traffic: Traffic? = null
        var updated: Long? = null
        var tick = 0
        while (currentCoroutineContext().isActive) {
            val status = attempt { api.status() }
            if (status.isSuccess) {
                last = status.getOrThrow()
                updated = System.currentTimeMillis()
            }
            if (tick % TRAFFIC_EVERY == 0) attempt { api.traffic() }.getOrNull()?.let { traffic = it }
            emit(
                ClientsState(
                    clients = last,
                    traffic = traffic,
                    error = status.exceptionOrNull(),
                    colours = colours.assign(last.filter { it.active }.map { it.name }),
                    updated = updated,
                    loopback = api.address.host in LOOPBACK,
                ),
            )
            tick++
            // Three seconds, or less when something asks for a fresh list right now.
            withTimeoutOrNull(POLL_MS) { refreshNow.receive() }
        }
    }

    fun add(name: String) = launchAction {
        container.requireApi().add(name)
        say("Клиент «$name» добавлен")
    }

    fun delete(name: String) = launchAction {
        container.requireApi().delete(name)
        say("Клиент «$name» удалён")
    }

    fun rename(old: String, new: String) = launchAction {
        container.requireApi().rename(old, new)
        say("Клиент «$old» переименован в «$new»")
    }

    fun setEnabled(name: String, enabled: Boolean) = launchAction {
        container.requireApi().setEnabled(name, enabled)
        say(if (enabled) "Пир «$name» включён" else "Пир «$name» выключен")
    }

    /** Asks for a fresh list without waiting for the next poll. */
    fun refresh() {
        refreshNow.trySend(Unit)
    }

    private fun say(text: String) {
        messages.trySend(text)
    }

    private fun launchAction(action: suspend () -> Unit) = viewModelScope.launch {
        if (!busy.compareAndSet(expect = false, update = true)) return@launch
        try {
            action()
            // The change is applied by the time the answer comes: show it at once, not in three seconds.
            refresh()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            say(e.message ?: "Неизвестная ошибка")
        } finally {
            busy.value = false
        }
    }
}
