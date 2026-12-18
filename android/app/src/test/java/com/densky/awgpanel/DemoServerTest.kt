package com.densky.awgpanel

import com.densky.awgpanel.data.PanelApi
import com.densky.awgpanel.data.PanelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * The API layer against the real panel code: the demo server of docs/android-client.md, section 7,
 * which is awg_panel.py itself with invented clients.
 *
 * Skipped unless the demo is running and Gradle is started with `-PdemoServer`:
 *
 *     python panel_demo.py                                  # http://127.0.0.1:51899/  (admin / demo)
 *     gradlew :app:testDebugUnitTest -PdemoServer
 */
class DemoServerTest {
    private val http = OkHttpClient()
    private val api = PanelApi(http, "http://127.0.0.1:51899/".toHttpUrl(), "admin", "demo")

    @Before
    fun requireDemo() {
        assumeTrue("The demo server is not running or Gradle was started without -PdemoServer", System.getProperty("awg.demo") == "true")
    }

    @Test
    fun `status lists the demo's clients and counts speeds from the second poll on`() = runBlocking {
        val first = api.status()
        // The demo: alice, bob and carol transfer data, henry is online, dave is off. Another test
        // renames grace and deletes frank, and the demo keeps changes until it is restarted, so
        // only the clients nobody touches are checked here.
        val names = first.map { it.name }
        assertTrue(names.containsAll(listOf("alice", "bob", "carol", "dave", "henry", "iris")))
        assertEquals(setOf("alice", "bob", "carol"), first.filter { it.active }.map { it.name }.toSet())
        assertEquals("dave", first.single { !it.enabled }.name)
        assertTrue(first.all { it.cfg })

        // The panel counts a speed between two polls; a poll a second later already has real numbers.
        delay(1_100)
        val second = api.status()
        assertTrue(second.first { it.name == "alice" }.rin > 0)
        assertTrue(second.first { it.name == "henry" }.rin == 0L)
        assertTrue(second.first { it.name == "alice" }.level >= 1)
    }

    @Test
    fun `traffic reports the month`() = runBlocking {
        val traffic = api.traffic()
        assertTrue(traffic.month.matches(Regex("[а-я]+ \\d{4}")))
        assertTrue(traffic.serverTracked)
        assertTrue(traffic.vpnRxTx!!.first > 0)
        assertTrue(traffic.since.isNotEmpty())
    }

    @Test
    fun `the config carries the client's keys and the obfuscation parameters`() = runBlocking {
        val config = api.config("alice")
        assertTrue(config.startsWith("[Interface]\nPrivateKey = PRIV-alice\n"))
        assertTrue(config.contains("Address = 10.8.0.2/24\n"))
        assertTrue(config.contains("PresharedKey = PSK-alice\n"))
        assertTrue(config.contains("Endpoint = vpn.example.com:51820\n"))
        // Jc ... H4: the lines a plain WireGuard ignores.
        for (parameter in listOf("Jc", "Jmin", "Jmax", "S1", "S2", "H1", "H2", "H3", "H4")) {
            assertTrue("$parameter is missing", config.contains("\n$parameter = "))
        }
    }

    @Test
    fun `an unknown client has no config`(): Unit = runBlocking {
        assertEquals(404, expects<PanelException.Http> { api.config("nobody") }.code)
    }

    @Test
    fun `a wrong password is 401`(): Unit = runBlocking {
        val wrong = PanelApi(http, api.address, "admin", "not-the-password")
        expects<PanelException.BadCredentials> { wrong.traffic() }
    }

    @Test
    fun `the same server under another Host is 403`(): Unit = runBlocking {
        // Same machine, same port, but the panel compares Host with its own address: "localhost:51899" is a stranger.
        val stranger = PanelApi(http, "http://localhost:51899/".toHttpUrl(), "admin", "demo")
        expects<PanelException.Refused> { stranger.traffic() }
    }

    @Test
    fun `rename, toggle and delete go through`() = runBlocking {
        // The demo keeps changes until it is restarted, so this test must be repeatable against
        // a demo it has already run on: whatever grace is called now, it becomes "grace-renamed".
        val current = api.status().first { it.name.startsWith("grace") }.name
        val target = "grace-renamed"
        if (current != target) api.rename(current, target)

        api.setEnabled(target, enabled = false)
        val after = api.status()
        assertFalse(after.any { it.name == current && current != target })
        assertEquals(false, after.single { it.name == target }.enabled)

        api.setEnabled(target, enabled = true)
        assertEquals(true, api.status().single { it.name == target }.enabled)

        if (api.status().any { it.name == "frank" }) {
            api.delete("frank")
            assertFalse(api.status().any { it.name == "frank" })
        }
    }

    @Test
    fun `the demo refuses to add a client and says why`(): Unit = runBlocking {
        val refused = expects<PanelException.Rejected> { api.add("newcomer") }
        assertEquals("не удалось сгенерировать ключи (wg genkey / wg pubkey / wg genpsk)", refused.message)
    }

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
