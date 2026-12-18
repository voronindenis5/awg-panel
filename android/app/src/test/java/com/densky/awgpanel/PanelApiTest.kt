package com.densky.awgpanel

import com.densky.awgpanel.data.Client
import com.densky.awgpanel.data.PanelApi
import com.densky.awgpanel.data.PanelException
import com.densky.awgpanel.data.Traffic
import java.util.Base64
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The contract of the panel's API (docs/android-client.md, section 3) against a server that answers exactly like it. */
class PanelApiTest {
    private lateinit var server: MockWebServer
    private lateinit var api: PanelApi
    private val http = OkHttpClient()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = PanelApi(http, server.url("/"), LOGIN, PASSWORD)
    }

    @After
    fun tearDown() {
        // One test shuts the server down itself; a second shutdown of the same server is not an error.
        runCatching { server.shutdown() }
    }

    @Test
    fun `status is parsed field for field`() = runBlocking {
        server.enqueue(json(STATUS_JSON))
        val clients = api.status()
        assertEquals(4, clients.size)
        assertEquals(
            Client(
                name = "alice", ip = "10.8.0.2", cfg = true, online = true, enabled = true, hs = "3 сек",
                rx = 1589392697304L, tx = 55939779912L, rin = 2400000L, rout = 800000L, active = true, level = 4,
            ),
            clients[0],
        )
        // dave is switched off, iris has been away for three days: both parsed the same way.
        assertEquals(listOf("alice", "henry", "dave", "iris"), clients.map { it.name })
        assertEquals(false, clients[2].enabled)
        assertEquals(false, clients[3].online)
        assertEquals("3 дн", clients[3].hs)
    }

    @Test
    fun `an unknown field does not break an older app`() = runBlocking {
        server.enqueue(json("""[{"name":"alice","ip":"10.8.0.2","cfg":true,"online":false,"enabled":true,"hs":"никогда","rx":0,"tx":0,"rin":0,"rout":0,"active":false,"level":0,"hs_ts":0,"colour":"green"}]"""))
        assertEquals("alice", api.status().single().name)
    }

    @Test
    fun `every request carries the credentials and the panel's own Host`() = runBlocking {
        server.enqueue(json("[]"))
        api.status()
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/status", request.path)
        assertEquals(basic(LOGIN, PASSWORD), request.getHeader("Authorization"))
        // The panel compares the Host header with its own address and refuses a stranger with 403.
        assertEquals(server.url("/").let { "${it.host}:${it.port}" }, request.getHeader("Host"))
    }

    @Test
    fun `traffic is parsed`() = runBlocking {
        server.enqueue(json(TRAFFIC_JSON))
        val traffic = api.traffic()
        assertEquals("декабрь 2026", traffic.month)
        assertEquals(listOf(442706690048L, 40928018432L), traffic.nic)
        assertEquals(listOf(416627556352L, 23219666944L), traffic.vpn)
        assertEquals("26.11.2026 18:12", traffic.since)
        assertEquals(3, traffic.clients)
        assertEquals(true, traffic.serverTracked)
        assertEquals(442706690048L to 40928018432L, traffic.serverRxTx)
        assertEquals(416627556352L to 23219666944L, traffic.vpnRxTx)
        assertEquals("/api/traffic", server.takeRequest().path)
    }

    @Test
    fun `traffic without the server's counter is not trusted for its tile`() = runBlocking {
        server.enqueue(json("""{"month": "декабрь 2026", "nic": [1, 2], "vpn": [3, 4], "since": "", "clients": 0, "nic_tracked": false}"""))
        val traffic = api.traffic()
        assertEquals(false, traffic.serverTracked)
        assertEquals(3L to 4L, traffic.vpnRxTx)
        assertEquals("", traffic.since)
    }

    @Test
    fun `a password in Cyrillic reaches the panel intact`() = runBlocking {
        val cyrillic = PanelApi(http, server.url("/"), "admin", "пароль")
        server.enqueue(json("[]"))
        cyrillic.status()
        val header = server.takeRequest().getHeader("Authorization")!!
        assertEquals("admin:пароль", String(Base64.getDecoder().decode(header.removePrefix("Basic ")), Charsets.UTF_8))
    }

    @Test
    fun `the config is the plain text the panel sends`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(CONFIG_TEXT))
        assertEquals(CONFIG_TEXT, api.config("alice"))
        val request = server.takeRequest()
        assertEquals("/conf/alice", request.path)
        assertEquals(basic(LOGIN, PASSWORD), request.getHeader("Authorization"))
    }

    @Test
    fun `add sends the form with both markers the panel insists on`() = runBlocking {
        server.enqueue(json("""{"ok": true, "msg": "Клиент добавлен"}"""))
        api.add("laptop")
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        // Exactly "json=1": the panel compares the whole query string.
        assertEquals("/add?json=1", request.path)
        // Without this header the panel answers "403 cross-site request refused".
        assertEquals("1", request.getHeader("X-Awg-Panel"))
        assertEquals(basic(LOGIN, PASSWORD), request.getHeader("Authorization"))
        assertTrue(request.getHeader("Content-Type")!!.startsWith("application/x-www-form-urlencoded"))
        assertEquals("name=laptop", request.body.readUtf8())
        // The panel refuses a POST whose Origin belongs to another site; an app sends none.
        assertNull(request.getHeader("Origin"))
    }

    @Test
    fun `delete, rename and toggle use their own paths and fields`() = runBlocking {
        val done = json("""{"ok": true, "msg": "Состояние изменено"}""")
        repeat(4) { server.enqueue(done) }
        api.delete("dave")
        api.rename("eve", "evelyn")
        api.setEnabled("iris", enabled = false)
        api.setEnabled("iris", enabled = true)
        val recorded = (1..4).map { server.takeRequest() }
        assertEquals("/del?json=1", recorded[0].path)
        assertEquals("name=dave", recorded[0].body.readUtf8())
        assertEquals("/rename?json=1", recorded[1].path)
        assertEquals("old=eve&new=evelyn", recorded[1].body.readUtf8())
        assertEquals("/toggle?json=1", recorded[2].path)
        assertEquals("name=iris&state=off", recorded[2].body.readUtf8())
        assertEquals("name=iris&state=on", recorded[3].body.readUtf8())
        // Every one of them carried the header without which the panel answers 403.
        assertTrue(recorded.all { it.getHeader("X-Awg-Panel") == "1" })
    }

    @Test
    fun `a refusal is HTTP 200 and is reported with the panel's words`() = runBlocking {
        server.enqueue(json("""{"ok": false, "msg": "клиент уже существует"}"""))
        val refused = expects<PanelException.Rejected> { api.add("alice") }
        assertEquals("клиент уже существует", refused.message)
    }

    @Test
    fun `a wrong password is 401`(): Unit = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        expects<PanelException.BadCredentials> { api.status() }
    }

    @Test
    fun `a foreign Host or a missing header is 403`(): Unit = runBlocking {
        server.enqueue(MockResponse().setResponseCode(403))
        expects<PanelException.Refused> { api.add("alice") }
    }

    @Test
    fun `an unknown client is 404`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404).setBody("not found"))
        assertEquals(404, expects<PanelException.Http> { api.config("nobody") }.code)
    }

    @Test
    fun `no answer at all means the panel is unreachable`() = runBlocking {
        server.shutdown()
        val error = expects<PanelException.Unreachable> { api.traffic() }
        assertTrue(error.message!!.startsWith("Панель недоступна"))
    }

    @Test
    fun `something that is not the panel's JSON is an unexpected answer`(): Unit = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("<!doctype html><title>Other site</title>"))
        expects<PanelException.UnexpectedResponse> { api.status() }
    }

    @Test
    fun `the address is whatever the user typed, reduced to scheme, host and port`() {
        fun normalized(input: String) = PanelApi.parseAddress(input)?.toString()
        assertEquals("http://10.8.0.1:51821/", normalized("http://10.8.0.1:51821/"))
        assertEquals("http://10.8.0.1:51821/", normalized("10.8.0.1:51821"))
        assertEquals("http://10.8.0.1:51821/", normalized("  http://10.8.0.1:51821/index.html?q=1#top  "))
        assertEquals("https://panel.example.com:8443/", normalized("https://user:pw@panel.example.com:8443/"))
        assertEquals("http://10.8.0.1/", normalized("http://10.8.0.1"))
        assertNull(PanelApi.parseAddress(""))
        assertNull(PanelApi.parseAddress("   "))
        assertNull(PanelApi.parseAddress("ftp://10.8.0.1:51821/"))
    }

    private fun json(body: String) = MockResponse().setResponseCode(200).setBody(body)

    private fun basic(login: String, password: String) = okhttp3.Credentials.basic(login, password, Charsets.UTF_8)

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

    private companion object {
        const val LOGIN = Fixtures.LOGIN
        const val PASSWORD = Fixtures.PASSWORD

        /** The answers of the panel are kept in one place: the UI tests render the same ones. */
        val STATUS_JSON = Fixtures.STATUS_JSON
        val TRAFFIC_JSON = Fixtures.TRAFFIC_JSON
        val CONFIG_TEXT = Fixtures.CONFIG_TEXT
    }
}
