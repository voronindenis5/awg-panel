package com.densky.awgpanel.data

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.UnknownServiceException
import javax.net.ssl.SSLException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The panel adds fields now and then: the ones this app does not know must not break it. */
val json = Json { ignoreUnknownKeys = true }

/** Address, login and password as the user saved them. */
data class PanelSettings(val server: String, val login: String, val password: String) {
    /** True when there is enough to talk to the panel. */
    val isComplete: Boolean
        get() = login.isNotEmpty() && password.isNotEmpty() && PanelApi.parseAddress(server) != null
}

/** One row of `GET /api/status`, field for field. */
@Serializable
data class Client(
    val name: String,
    val ip: String,
    /** The panel can build a config for this client; when false there is no config and no QR to show. */
    val cfg: Boolean = false,
    val online: Boolean,
    val enabled: Boolean,
    /** How long ago the last handshake was, a ready Russian string: `никогда`, `47 сек`, `3 дн`. */
    val hs: String,
    val rx: Long,
    val tx: Long,
    val rin: Long,
    val rout: Long,
    val active: Boolean,
    val level: Int,
)

/** `GET /api/traffic`: the month's counters. */
@Serializable
data class Traffic(
    val month: String,
    /** `[received, sent]` by the server's network interface. */
    val nic: List<Long>,
    /** `[received, sent]` by all the VPN clients. */
    val vpn: List<Long>,
    val since: String,
    val clients: Int,
    val nic_tracked: Boolean,
) {
    /** False when the panel does not count the server's interface: its tile is not to be shown. */
    val serverTracked: Boolean get() = nic_tracked && nic.size >= 2

    val serverRxTx: Pair<Long, Long>? get() = nic.pair()

    val vpnRxTx: Pair<Long, Long>? get() = vpn.pair()

    private fun List<Long>.pair(): Pair<Long, Long>? = if (size >= 2) this[0] to this[1] else null
}

/** Answer to a POST. It is HTTP 200 both when the panel did the job and when it refused it. */
@Serializable
data class ActionResult(val ok: Boolean, val msg: String)

/** What went wrong while talking to the panel. The message is already fit to show to the user. */
sealed class PanelException(message: String, cause: Throwable? = null) : IOException(message, cause) {
    /** No answer at all: the VPN is off, the address is wrong, or plain HTTP is not allowed for the host. */
    class Unreachable(cause: Throwable) : PanelException("Панель недоступна: ${reason(cause)}", cause)

    class BadCredentials : PanelException("Неверный логин или пароль")

    class Refused : PanelException("Панель отклонила запрос (403): сверьте адрес панели в настройках")

    /** Any other code: 404 for an unknown client, 500 or 503 when the panel's `qrencode` fails. */
    class Http(val code: Int) : PanelException("Ошибка сервера: $code")

    /** The panel answered `{"ok": false, "msg": ...}`: its message is already written for a human. */
    class Rejected(reason: String) : PanelException(reason)

    class UnexpectedResponse(cause: Throwable) : PanelException("Панель прислала неожиданный ответ", cause)

    class NotConfigured : PanelException("Не заданы адрес панели, логин и пароль")

    private companion object {
        /** OkHttp's own messages are English and technical; these say the same in words. */
        fun reason(cause: Throwable): String = when (cause) {
            is SocketTimeoutException -> "нет ответа (таймаут)"
            is ConnectException -> "соединение не установлено"
            is UnknownHostException -> "адрес не разрешается"
            is UnknownServiceException -> "обычный HTTP не разрешён для этого адреса"
            is SSLException -> "ошибка TLS"
            else -> cause.message ?: "нет ответа"
        }
    }
}
