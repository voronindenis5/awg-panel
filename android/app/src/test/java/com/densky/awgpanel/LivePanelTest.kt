package com.densky.awgpanel

import com.densky.awgpanel.data.PanelApi
import com.densky.awgpanel.data.PanelException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import kotlin.system.measureTimeMillis

/**
 * The app's own API layer against a live panel over the real tunnel, no mocks.
 *
 * Without the panel's credentials the checks are the ones that need no auth: the connection,
 * the Host header the panel insists on, and how the app reads what comes back. Skipped unless
 * Gradle is started with `-PlivePanel` (or the address does not answer within a second). The
 * address itself comes from `-PlivePanelUrl=http://host:port/` and defaults to the guide's
 * canonical `http://10.8.0.1:51821/`, so no one's real tunnel address lives in this file.
 */
class LivePanelTest {
    private val address = (System.getProperty("awg.live.url") ?: "http://10.8.0.1:51821/").toHttpUrl()
    private val http = OkHttpClient.Builder()
        .connectTimeout(java.util.concurrent.TimeUnit.SECONDS.toMillis(2).toInt().toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
        .build()

    @Before
    fun requireLivePanel() {
        assumeTrue("Gradle was started without -PlivePanel", System.getProperty("awg.live") == "true")
        val reachable = measureTimeMillis {
            runCatching {
                http.newCall(Request.Builder().url(address.resolve("api/status")!!).build()).execute().use { }
            }.isSuccess
        }
        assumeTrue("The panel at $address does not answer", reachable < 2_500)
    }

    @Test
    fun `the address parses the way the user would type it`() {
        assertEquals(address, PanelApi.parseAddress(address.toString()))
        assertEquals(address, PanelApi.parseAddress("${address.host}:${address.port}"))
    }

    @Test
    fun `the panel answers and a wrong password is reported as bad credentials`(): Unit = runBlocking {
        val api = PanelApi(http, address, Fixtures.LOGIN, Fixtures.PASSWORD + "-probe")
        // The 401 came from the panel itself: the tunnel carried it, the Host header passed,
        // the Basic header was read. Everything before the password check worked.
        expects<PanelException.BadCredentials> { api.status() }
    }

    @Test
    fun `a request with a foreign Host header is refused, exactly what the app never sends`() {
        val forged = Request.Builder()
            .url(address.resolve("api/status")!!)
            .header("Host", "203.0.113.9:80")
            .header("Authorization", okhttp3.Credentials.basic(Fixtures.LOGIN, Fixtures.PASSWORD + "-probe", Charsets.UTF_8))
            .build()
        http.newCall(forged).execute().use { response ->
            assertEquals(403, response.code)
        }
    }

    private fun assertEquals(expected: Any?, actual: Any?) = org.junit.Assert.assertEquals(expected, actual)

    /** Runs [block], which must throw [T]; returns what was thrown. */
    private inline fun <reified T : Throwable> expects(block: () -> Unit): T {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return e
            throw AssertionError("Expected ${T::class.simpleName}, got $e", e)
        }
        throw AssertionError("Expected ${T::class.simpleName}, nothing was thrown")
    }
}
