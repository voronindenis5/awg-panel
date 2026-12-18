package com.densky.awgpanel.data

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.densky.awgpanel.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** The settings screen: what the user typed, what "Проверить связь" said, and the saving. */
class SettingsViewModel(private val container: AppContainer) : ViewModel() {
    data class Form(
        val server: String = BuildConfig.DEFAULT_SERVER,
        val login: String = "",
        val password: String = "",
    )

    sealed interface Check {
        data object Running : Check

        /** [month] is what the panel's `/api/traffic` reports: proof that the answer came from the panel. */
        data class Ok(val month: String) : Check

        data class Failed(val reason: String) : Check
    }

    private val _form = MutableStateFlow(Form())
    val form: StateFlow<Form> = _form.asStateFlow()

    private val _check = MutableStateFlow<Check?>(null)
    val check: StateFlow<Check?> = _check.asStateFlow()

    private val _saved = Channel<Unit>(Channel.BUFFERED)

    /** Fires once per saving: the screen that listens leaves the settings. */
    val saved: Flow<Unit> = _saved.receiveAsFlow()

    /** Grows with every edit: a check started before an edit is not shown after it. */
    private var edits = 0

    init {
        viewModelScope.launch {
            try {
                val settings = container.settings()
                // On the first run the stored address is empty: the debug build starts with the demo server's.
                _form.value = Form(settings.server.ifEmpty { BuildConfig.DEFAULT_SERVER }, settings.login, settings.password)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _check.value = Check.Failed(e.message ?: "Не удалось прочитать настройки")
            }
        }
    }

    fun edit(form: Form) {
        edits++
        _form.value = form
        if (_check.value !is Check.Running) _check.value = null
    }

    /** "Проверить связь": talks to the panel with what is typed right now, saved or not. */
    fun test() = viewModelScope.launch {
        val api = apiFor(_form.value) ?: return@launch
        val started = edits
        _check.value = Check.Running
        val result = try {
            Check.Ok(api.traffic().month)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Check.Failed(e.message ?: "Неизвестная ошибка")
        }
        if (edits == started) _check.value = result
    }

    /** Saves what is typed. The first request that fails reports why instead of saving. */
    fun save() = viewModelScope.launch {
        val form = _form.value
        val api = apiFor(form) ?: return@launch
        val stored = try {
            container.save(PanelSettings(api.address.toString(), form.login, form.password))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        if (stored) {
            _saved.send(Unit)
        } else {
            _check.value = Check.Failed("Не удалось сохранить настройки")
        }
    }

    /** The API for the form as typed, or null after saying what is wrong with the form. */
    private fun apiFor(form: Form): PanelApi? {
        val address = PanelApi.parseAddress(form.server)
        return when {
            form.server.isBlank() || form.login.isEmpty() || form.password.isEmpty() -> {
                _check.value = Check.Failed("Заполните адрес панели, логин и пароль")
                null
            }
            address == null -> {
                _check.value = Check.Failed("Не удалось разобрать адрес. Пример: http://10.8.0.1:51821/")
                null
            }
            else -> PanelApi(container.http, address, form.login, form.password)
        }
    }
}
