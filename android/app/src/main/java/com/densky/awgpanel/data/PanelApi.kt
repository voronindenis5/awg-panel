package com.densky.awgpanel.data

import java.io.IOException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Everything the panel's API has (docs/android-client.md, section 3), in one class. */
class PanelApi(
    private val http: OkHttpClient,
    /** Scheme, host and port only: the panel lives in the root of its address. */
    val address: HttpUrl,
    login: String,
    password: String,
) {
    // The panel decodes the pair as UTF-8. OkHttp's default is ISO-8859-1, which would turn a
    // Cyrillic password into question marks before it even leaves the phone.
    private val auth = Credentials.basic(login, password, Charsets.UTF_8)

    /** Clients with their state, the panel's own order: active first, then online, then by name. */
    suspend fun status(): List<Client> = decode(call(get("api/status")))

    /** The month's traffic. */
    suspend fun traffic(): Traffic = decode(call(get("api/traffic")))

    /** The client's WireGuard config as text, private key included. `PanelException.Http` (404) when there is none. */
    suspend fun config(name: String): String = call(get("conf/$name"))

    suspend fun add(name: String) = post("add", "name" to name)

    suspend fun delete(name: String) = post("del", "name" to name)

    suspend fun rename(old: String, new: String) = post("rename", "old" to old, "new" to new)

    suspend fun setEnabled(name: String, enabled: Boolean) =
        post("toggle", "name" to name, "state" to if (enabled) "on" else "off")

    private fun get(path: String): Request =
        Request.Builder().url(address.resolve(path)!!).header("Authorization", auth).build()

    /** Throws `PanelException.Rejected` with the panel's message when it refused the operation. */
    private suspend fun post(path: String, vararg fields: Pair<String, String>) {
        val form = FormBody.Builder().apply { fields.forEach { (key, value) -> add(key, value) } }.build()
        val request = Request.Builder()
            // The panel compares the whole query string with "json=1": nothing else may be in it.
            .url(address.newBuilder().addPathSegments(path).addQueryParameter("json", "1").build())
            .header("Authorization", auth)
            // Without this header the panel answers 403: it is what keeps other web pages out.
            .header("X-Awg-Panel", "1")
            .post(form)
            .build()
        val result: ActionResult = decode(call(request))
        if (!result.ok) throw PanelException.Rejected(result.msg)
    }

    private inline fun <reified T> decode(text: String): T = try {
        json.decodeFromString<T>(text)
    } catch (e: IllegalArgumentException) {
        throw PanelException.UnexpectedResponse(e)
    }

    /**
     * One request on OkHttp's own threads. Cancelling the coroutine cancels the request, so
     * leaving the screen does not leave a call hanging until the read timeout.
     */
    private suspend fun call(request: Request): String = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWith(Result.failure(PanelException.Unreachable(e)))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use { Result.success(read(it)) }
                } catch (e: IOException) {
                    // read() reports the panel's refusals as PanelException, which is an IOException too:
                    // those stay as they are, only a failure of the transport becomes "unreachable".
                    Result.failure(e as? PanelException ?: PanelException.Unreachable(e))
                }
                if (continuation.isActive) continuation.resumeWith(result)
            }
        })
    }

    private fun read(response: Response): String {
        when (response.code) {
            401 -> throw PanelException.BadCredentials()
            403 -> throw PanelException.Refused()
        }
        if (!response.isSuccessful) throw PanelException.Http(response.code)
        return response.body?.string() ?: ""
    }

    companion object {
        /**
         * The panel's address from whatever the user typed: `10.8.0.1:51821`,
         * `http://10.8.0.1:51821/` and `10.8.0.1:51821/index.html` all give the same result.
         * Null when it is not an address at all.
         */
        fun parseAddress(input: String): HttpUrl? {
            val text = input.trim()
            if (text.isEmpty()) return null
            val url = (if ("://" in text) text else "http://$text").toHttpUrlOrNull() ?: return null
            return url.newBuilder()
                .username("")
                .password("")
                .encodedPath("/")
                .query(null)
                .fragment(null)
                .build()
        }
    }
}
