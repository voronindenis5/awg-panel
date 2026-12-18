package com.densky.awgpanel.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.inspector.WindowInspector
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.espresso.AppNotIdleException
import androidx.test.espresso.IdlingPolicies
import com.densky.awgpanel.Fixtures
import com.densky.awgpanel.data.PanelSettings
import com.densky.awgpanel.data.PanelSettingsStore
import java.io.File
import java.lang.reflect.Modifier as JvmModifier
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import okhttp3.Credentials
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.fail
import org.robolectric.Shadows.shadowOf

/** The application of the UI tests. The real one opens the encrypted storage, and a JVM has no Keystore. */
class TestApp : Application()

/** The settings as plain memory: what the UI tests hand to the app instead of the encrypted file. */
class MemorySettingsStore(var settings: PanelSettings = PanelSettings("", "", "")) : PanelSettingsStore {
    override fun load(): PanelSettings = settings

    override fun save(settings: PanelSettings): Boolean {
        this.settings = settings
        return true
    }
}

/**
 * A panel that answers like the real one and remembers every operation it was asked to perform.
 *
 * It answers by path rather than from a queue: the screen polls it every three seconds on its
 * own, so a queue would be emptied by polls instead of by what the test does.
 */
class FakePanel : AutoCloseable {
    private val server = MockWebServer()

    /** The only password this panel accepts; the login is [Fixtures.LOGIN]. */
    var password: String = Fixtures.PASSWORD

    /** Every POST, in the order they arrived. */
    val operations = CopyOnWriteArrayList<RecordedRequest>()

    /** Names this panel refuses to add, as a real one refuses when the addresses have run out. */
    var refusedNames: Set<String> = emptySet()

    /** What `/api/status` answers; the demo's nine clients unless a test needs another shape. */
    var statusJson: String = Fixtures.NINE_STATUS_JSON

    fun start(): FakePanel {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath ?: ""
                if (request.method == "POST") operations += request
                if (request.getHeader("Authorization") != Credentials.basic(Fixtures.LOGIN, password, Charsets.UTF_8)) {
                    return MockResponse().setResponseCode(401)
                }
                if (path.startsWith("/conf/")) return MockResponse().setResponseCode(200).setBody(Fixtures.CONFIG_TEXT)
                if (path == "/api/status") return json(statusJson)
                if (path == "/api/traffic") return json(Fixtures.TRAFFIC_JSON)
                // The body is cloned: reading it here must not leave the request empty for whoever awaits it.
                if (path == "/add" && request.body.clone().readUtf8().substringAfter('=') in refusedNames) {
                    return json("""{"ok": false, "msg": "нет свободных адресов в 10.8.0.0/24"}""")
                }
                val message = when (path) {
                    "/add" -> "Клиент добавлен"
                    "/del" -> "Клиент удалён"
                    "/rename" -> "Переименовано"
                    "/toggle" -> "Состояние изменено"
                    else -> return MockResponse().setResponseCode(404)
                }
                return json("""{"ok": true, "msg": "$message"}""")
            }
        }
        server.start()
        return this
    }

    /** The panel's address as the user would type it. */
    val address: String get() = server.url("/").toString()

    /**
     * Waits for the first operation on [path] and returns it.
     *
     * The operation is sent by a coroutine that continues on the main looper, so the loop keeps
     * that looper moving while it waits; a sleeping test thread would leave it parked forever.
     */
    fun awaitOperation(path: String): RecordedRequest {
        val looper = shadowOf(Looper.getMainLooper())
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            operations.firstOrNull { it.requestUrl?.encodedPath == path }?.let { return it }
            looper.idle()
            Thread.sleep(10)
        }
        fail("No operation on $path reached the panel; got ${operations.map { it.requestUrl?.encodedPath }}")
        throw AssertionError("unreachable")
    }

    override fun close() {
        server.shutdown()
    }

    private fun json(body: String) = MockResponse().setResponseCode(200).setBody(body)
}

/**
 * One second of Espresso's patience instead of a minute: a wait that never ends (a dialog window
 * under Robolectric, see [forceSettle]) should fail fast rather than stall the whole suite.
 */
fun shortenIdlePolicy(seconds: Long = 1) {
    IdlingPolicies.setMasterPolicyTimeout(seconds, TimeUnit.SECONDS)
}

/**
 * Brings every window to rest, including the ones Compose's own idle wait never will.
 *
 * A dialog with a text field under Robolectric leaves its layout node in the measure queue
 * forever: the traversal that would clear it never runs in a Robolectric dialog window. This
 * converges by hand — recomposition (a field writes its height during layout, so frames and
 * layout take turns) and a forced measure/layout pass on each window that is still pending —
 * until two rounds in a row leave nothing pending.
 */
fun ComposeTestRule.forceSettle(maxPasses: Int = 24) {
    val looper = shadowOf(Looper.getMainLooper())
    val viewClass = Class.forName("androidx.compose.ui.platform.AndroidComposeView")
    val pass = viewClass.getMethod("measureAndLayoutForTest")
    var stable = 0
    var passes = 0
    while (passes < maxPasses && stable < 2) {
        looper.idle()
        repeat(3) { mainClock.advanceTimeByFrame() }
        looper.idle()
        val pending = pendingRoots(this)
        if (pending.isEmpty()) {
            stable++
            continue
        }
        stable = 0
        for (view in pending) {
            if (view.javaClass != viewClass) continue
            runCatching { pass.invoke(view) }
        }
        passes++
    }
}

/**
 * An interaction with the screen: settles first (so lookups do not wait), runs the block, and
 * forgives it one idleness complaint — an action that changed the layout makes its own trailing
 * wait unmeetable, and the second settle clears what it stirred up.
 */
fun ComposeTestRule.act(block: () -> Unit) {
    forceSettle()
    try {
        block()
    } catch (e: AppNotIdleException) {
        // The mutation of this very action is what the wait could not get past.
    }
    forceSettle()
}

/**
 * Puts the text in the field in one step, through the field's own SetText action.
 *
 * The keyboard imitation of the test framework does not reach a text field inside a dialog
 * window under Robolectric: the field's input session is dead there, and the framework's
 * text input goes through it. The action, invoked directly, takes the plain onValueChange
 * path and lands — in a dialog window as anywhere else.
 */
fun ComposeTestRule.setText(node: SemanticsNodeInteraction, text: String) = act {
    val action = checkNotNull(node.fetchSemanticsNode().config[SemanticsActions.SetText]?.action) {
        "SetText is not defined for this node"
    }
    action(AnnotatedString(text))
}

/** Writes what the screen shows to app/build/reports/screenshots/<name>.png. */
fun ComposeTestRule.screenshot(name: String) {
    forceSettle()
    runOnUiThread {
        val windows = WindowInspector.getGlobalWindowViews()
        check(windows.isNotEmpty()) { "no windows to capture" }
        val base = windows.first()
        val bitmap = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        for (window in windows) {
            val at = IntArray(2)
            window.getLocationOnScreen(at)
            canvas.save()
            canvas.translate(at[0].toFloat(), at[1].toFloat())
            window.draw(canvas)
            canvas.restore()
        }
        val dir = File("build/reports/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

/** The compose roots their owner still counts as waiting for measure or layout, as views. */
private fun pendingRoots(rule: ComposeTestRule): List<View> = buildList {
    val seen = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
    for (registry in findAll(rule, seen, "ComposeRootRegistry")) {
        val created = registry.javaClass.methods.first { it.name == "getCreatedComposeRoots" }.invoke(registry) as Set<*>
        for (root in created.filterNotNull()) {
            val isPending = root.javaClass.methods.first { it.name == "getHasPendingMeasureOrLayout" }.invoke(root)
            val view = root.javaClass.methods.first { it.name == "getView" }.invoke(root) as View
            if (isPending == true) add(view)
        }
    }
}

/** Every object reachable through instance fields, without cycles and without going too deep. */
private fun findAll(root: Any, seen: MutableSet<Any>, simpleName: String): List<Any> {
    val queue = ArrayDeque<Pair<Any, Int>>()
    seen.add(root)
    queue.addLast(root to 0)
    val found = mutableListOf<Any>()
    while (queue.isNotEmpty()) {
        val (obj, depth) = queue.removeFirst()
        if (obj.javaClass.simpleName == simpleName) {
            found += obj
            continue
        }
        if (depth >= 7 || obj is View || obj is Application || obj is CharSequence ||
            obj is Class<*> || obj.javaClass.simpleName.contains("inlined") || obj.javaClass.simpleName.contains("KClassImpl")
        ) {
            continue
        }
        var type: Class<*>? = obj.javaClass
        while (type != null && type != Any::class.java) {
            for (field in type.declaredFields) {
                if (field.type.isPrimitive || field.type == String::class.java || JvmModifier.isStatic(field.modifiers)) continue
                if (!runCatching { field.isAccessible = true }.isSuccess) continue
                val value: Any = runCatching { field.get(obj) }.getOrNull() ?: continue
                if (seen.add(value)) queue.addLast(value to depth + 1)
            }
            type = type.superclass
        }
    }
    return found
}
