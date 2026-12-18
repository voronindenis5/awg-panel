package com.densky.awgpanel.ui

import android.app.Application
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import com.densky.awgpanel.BuildConfig
import com.densky.awgpanel.Fixtures
import com.densky.awgpanel.R
import com.densky.awgpanel.data.AppContainer
import com.densky.awgpanel.data.PanelSettings
import com.densky.awgpanel.data.PanelSettingsStore
import com.densky.awgpanel.ui.theme.AwgPanelTheme
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The screens of the app, run on the JVM by Robolectric, against a panel that answers like the real one.
 * The whole way is real: screen → ViewModel → PanelApi → OkHttp → socket.
 *
 * Every interaction goes through [ComposeTestRule.act]: a dialog with a text field never idles
 * under Robolectric, so the harness settles the windows by hand before and after each step.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class, qualifiers = "ru-rRU-w360dp-h640dp-notnight-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppScreensTest {
    @get:Rule(order = 0)
    val compose = createComposeRule()

    private lateinit var panel: FakePanel
    private lateinit var store: MemorySettingsStore

    @Before
    fun setUp() {
        shortenIdlePolicy()
        panel = FakePanel().start()
        store = MemorySettingsStore(PanelSettings(panel.address, Fixtures.LOGIN, Fixtures.PASSWORD))
    }

    @After
    fun tearDown() {
        panel.close()
    }

    @Test
    fun `the first run explains the VPN and where the first config comes from`() {
        showApp(MemorySettingsStore())
        verify { compose.onNodeWithText(string(R.string.intro_title_first)).assertIsDisplayed() }
        verify { compose.onNodeWithText(string(R.string.intro_vpn)).assertIsDisplayed() }
        verify { compose.onNodeWithText(string(R.string.intro_first_config)).assertIsDisplayed() }
        verify { compose.onNodeWithText(string(R.string.check_button)).assertIsDisplayed() }
        // The debug build comes with the demo server's address already typed in.
        verify { compose.onNode(hasSetTextAction() and hasText("http://127.0.0.1:51899/")).assertExists() }
        compose.screenshot("01-first-run")
    }

    @Test
    fun `the list shows what the panel said`() {
        showApp()
        awaitText("alice")
        compose.screenshot("02-clients-light")
        verify { compose.onNodeWithText("4 онлайн · 3 с трафиком").assertIsDisplayed() }
        verify { compose.onNodeWithText(string(R.string.tile_server)).assertIsDisplayed() }
        verify { compose.onNodeWithText("450.4 GB").assertIsDisplayed() }
        verify { compose.onNodeWithText("декабрь 2026").assertExists() }
        verify { compose.onNodeWithText("alice").assertIsDisplayed() }
        verify { compose.onNodeWithText("10.8.0.2").assertIsDisplayed() }
        verify { compose.onNodeWithText("рукопожатие: 3 сек").assertIsDisplayed() }
        verify { compose.onNodeWithText("↓ 1.4 TB").assertIsDisplayed() }
        verify { compose.onNodeWithText("+2.3 MB/с").assertExists() }
        // Dave is far down the list: the lazy column composes only what is on the screen.
        scrollTo(hasText(string(R.string.status_disabled)))
        verify { compose.onNodeWithText(string(R.string.status_disabled)).assertExists() }
    }

    @Test
    fun `on a narrow phone with large letters no row breaks or gets cut`() {
        // The phone the first live screenshots came from: 360 dp wide, the letters a third larger
        // than the default, long names, two-digit addresses.
        RuntimeEnvironment.setFontScale(1.3f)
        panel.statusJson = Fixtures.LONG_STATUS_JSON
        showApp()
        awaitText("laptop")
        compose.screenshot("09-large-letters-top")
        // The tiles and the title first, while they are on the screen. The title of the header
        // above them may wrap; everything else is one line or nothing.
        val mayWrap = setOf(app.getString(R.string.stats_title_fmt, "декабрь 2026"))
        assertEveryTextWhole(mayWrap = mayWrap)
        val names = listOf("laptop", "workstation", "mini_pc", "phone", "tablet", "tv", Fixtures.LONGEST_NAME)
        for ((index, name) in names.withIndex()) {
            // Two items sit above the clients: the traffic tiles and the "updated" line.
            compose.act { compose.onNode(hasScrollToIndexAction()).performScrollToIndex(index + 2) }
            if (index == 0) compose.screenshot("09-large-letters-first-rows")
            // A name at the length limit ends in an ellipsis by design; everything else stays whole.
            assertEveryTextWhole(except = setOf(Fixtures.LONGEST_NAME))
        }
        compose.screenshot("09-large-letters-bottom")
    }

    @Test
    fun `the traffic tiles fold into one line and unfold back, and stay folded on the way back`() {
        showApp()
        awaitText("alice")
        verify { compose.onNodeWithText(string(R.string.tile_vpn)).assertIsDisplayed() }
        tapDescription(string(R.string.stats_collapse))

        // The tiles are gone; their totals stay on the folded line.
        verify { compose.onNodeWithText(string(R.string.tile_vpn)).assertDoesNotExist() }
        verify { compose.onNodeWithText(app.getString(R.string.stats_title_fmt, "декабрь 2026")).assertIsDisplayed() }
        verify { compose.onNodeWithText("сервер 450.4 GB").assertIsDisplayed() }
        verify { compose.onNodeWithText("VPN-клиенты 409.6 GB").assertIsDisplayed() }
        compose.screenshot("10-stats-folded")

        // The fold is not the screen's memory: it outlives the way to a client's config and back.
        tapText("alice")
        awaitText("Конфиг · alice")
        tapDescription(string(R.string.back))
        awaitText("alice")
        verify { compose.onNodeWithText(string(R.string.tile_vpn)).assertDoesNotExist() }

        tapDescription(string(R.string.stats_expand))
        verify { compose.onNodeWithText(string(R.string.tile_vpn)).assertIsDisplayed() }
    }

    @Test
    @Config(qualifiers = "ru-rRU-w360dp-h640dp-night-xhdpi")
    fun `the list in the dark, in the colours of the panel's page`() {
        showApp()
        awaitText("alice")
        compose.screenshot("03-clients-night")
        // The screens are transparent over the gradient: a text with no colour of its own must
        // still take the theme's, not stay black at night.
        assertEquals(textColour, colourOf(app.getString(R.string.stats_title_fmt, "декабрь 2026")))
        longPress(compose.onNodeWithText("alice"))
        awaitText(string(R.string.action_disable))
        verify { compose.onNodeWithText(string(R.string.action_disable)).assertIsDisplayed() }
    }

    @Test
    @Config(qualifiers = "ru-rRU-w360dp-h640dp-night-xhdpi")
    fun `at night a failure is written in the colour of the theme`() {
        // The message of a failure has no colour of its own; in the dark it used to stay black.
        store.settings = store.settings.copy(password = Fixtures.PASSWORD + "-with-a-typo")
        showApp()
        awaitText("Неверный логин или пароль")
        assertEquals(textColour, colourOf("Неверный логин или пароль"))
        compose.screenshot("11-night-failure")
    }

    @Test
    fun `a wrong password leads to the settings, and the right one back to the list`() {
        store.settings = store.settings.copy(password = Fixtures.PASSWORD + "-with-a-typo")
        showApp()
        awaitText("Неверный логин или пароль")
        verify { compose.onNodeWithText("alice").assertDoesNotExist() }
        compose.screenshot("04-wrong-password")
        tapDescription(string(R.string.settings))

        verify { compose.onNodeWithText(string(R.string.settings_title)).assertIsDisplayed() }
        // The password is masked on screen, so the field is found by its label; the label only
        // exists as a separate node in the unmerged tree.
        val passwordField = hasSetTextAction() and hasAnyDescendant(hasText(string(R.string.password_label)))
        type(compose.onNode(passwordField, useUnmergedTree = true), Fixtures.PASSWORD)
        scrollTo(hasText(string(R.string.check_button)))
        tapText(string(R.string.check_button))
        awaitText("Связь есть: панель отвечает, учёт трафика за декабрь 2026.")
        compose.screenshot("05-settings")
        scrollTo(hasText(string(R.string.save_button)))
        tapText(string(R.string.save_button))

        awaitText("alice")
        assertEquals(Fixtures.PASSWORD, store.settings.password)
        // The panel's own address was stored, whatever the user may have typed around it.
        assertEquals(panel.address, store.settings.server)
    }

    @Test
    fun `a client is checked by the panel's rule before anything is sent`() {
        showApp()
        awaitText("alice")
        tapDescription(string(R.string.add_client))
        awaitText(string(R.string.add_title))
        val field = compose.onNode(hasSetTextAction())

        compose.setText(field, "ноутбук")
        verify { compose.onNodeWithText(string(R.string.name_invalid)).assertExists() }
        verify { compose.onNodeWithText(string(R.string.add_confirm)).assertIsNotEnabled() }

        replaceIn(field, "alice")
        verify { compose.onNodeWithText(string(R.string.name_taken)).assertExists() }
        verify { compose.onNodeWithText(string(R.string.add_confirm)).assertIsNotEnabled() }

        replaceIn(field, "laptop")
        verify { compose.onNodeWithText(string(R.string.add_confirm)).assertIsEnabled() }
        tap(compose.onNodeWithText(string(R.string.add_confirm)))

        val request = panel.awaitOperation("/add")
        assertEquals("name=laptop", request.body.readUtf8())
        verify { compose.onNodeWithText("Клиент «laptop» добавлен").assertIsDisplayed() }
        // Nothing but the one good request left the phone.
        assertEquals(listOf("/add"), panel.operations.map { it.requestUrl?.encodedPath })
    }

    @Test
    fun `what the panel refuses is shown in the panel's own words`() {
        panel.refusedNames = setOf("overflow")
        showApp()
        awaitText("alice")
        tapDescription(string(R.string.add_client))
        awaitText(string(R.string.add_title))
        type(compose.onNode(hasSetTextAction()), "overflow")
        tapText(string(R.string.add_confirm))
        awaitText("нет свободных адресов в 10.8.0.0/24")
    }

    @Test
    fun `a long press opens the actions, and switching a client off reaches the panel`() {
        showApp()
        awaitText("alice")
        longPress(compose.onNodeWithText("alice"))
        verify { compose.onNodeWithText(string(R.string.action_config)).assertIsDisplayed() }
        tapText(string(R.string.action_disable))

        val request = panel.awaitOperation("/toggle")
        assertEquals("name=alice&state=off", request.body.readUtf8())
        assertEquals("1", request.getHeader("X-Awg-Panel"))
        assertEquals("/toggle?json=1", request.path)
        verify { compose.onNodeWithText("Пир «alice» выключен").assertIsDisplayed() }
    }

    @Test
    fun `a client without a private key has no config to show`() {
        showApp()
        awaitText("alice")
        openActions("grace")
        verify { compose.onNodeWithText(string(R.string.action_config)).assertDoesNotExist() }
        verify { compose.onNodeWithText(string(R.string.action_rename)).assertIsDisplayed() }
    }

    @Test
    fun `renaming sends the old and the new name, and not when nothing changed`() {
        showApp()
        awaitText("alice")
        openActions("dave")
        tapText(string(R.string.action_rename))
        awaitText(string(R.string.name_label))
        val field = compose.onNode(hasSetTextAction())
        verify { field.assert(hasText("dave")) }
        // The same name again is nothing to ask the panel about.
        verify { compose.onNodeWithText(string(R.string.rename_confirm)).assertIsNotEnabled() }

        replaceIn(field, "david")
        tapText(string(R.string.rename_confirm))

        val body = panel.awaitOperation("/rename").body.readUtf8()
        assertEquals(setOf("old=dave", "new=david"), body.split('&').toSet())
        verify { compose.onNodeWithText("Клиент «dave» переименован в «david»").assertIsDisplayed() }
    }

    @Test
    fun `deleting asks first and says what happens to the config`() {
        showApp()
        awaitText("alice")
        openActions("iris")
        tapText(string(R.string.action_delete))
        awaitText("Удалить «iris»?")
        verify { compose.onNodeWithText(string(R.string.delete_warning)).assertIsDisplayed() }
        assertTrue(panel.operations.isEmpty())

        tapText(string(R.string.delete_confirm))
        assertEquals("name=iris", panel.awaitOperation("/del").body.readUtf8())
        verify { compose.onNodeWithText("Клиент «iris» удалён").assertIsDisplayed() }
    }

    @Test
    fun `the config screen draws the QR code and hands the config over all three ways`() {
        showApp()
        awaitText("alice")
        tapText("alice")
        awaitText("Конфиг · alice")
        awaitText(string(R.string.config_qr_cd), onDescription = true)
        verify { compose.onNodeWithContentDescription(string(R.string.config_qr_cd)).assertIsDisplayed() }
        // The text with the private key is not on the screen until it is asked for.
        verify { compose.onNodeWithText("PrivateKey", substring = true).assertDoesNotExist() }
        compose.screenshot("06-config")

        // Way 1: straight into AmneziaVPN.
        scrollTo(hasText(string(R.string.config_open_amnezia)))
        tapText(string(R.string.config_open_amnezia))
        val direct = checkNotNull(shadowOf(app).nextStartedActivity) { "nothing was started" }
        assertEquals("org.amnezia.vpn.IMPORT_CONFIG", direct.action)
        assertEquals("org.amnezia.vpn", direct.`package`)
        assertEquals(Fixtures.CONFIG_TEXT, direct.getStringExtra("CONFIG"))
        assertTrue(direct.hasCategory(Intent.CATEGORY_DEFAULT))

        // Way 2: the config as text, through the system's share sheet — AmneziaVPN, when
        // installed, is among the targets the sheet offers, not a shortcut past it.
        scrollTo(hasText(string(R.string.config_share)))
        tapText(string(R.string.config_share))
        val share = shadowOf(app).nextStartedActivity!!.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND, share.action)
        assertEquals("text/plain", share.type)
        assertEquals(Fixtures.CONFIG_TEXT, share.getStringExtra(Intent.EXTRA_TEXT))

        // Way 3: a .conf file. What matters: the config is written where the FileProvider's URI
        // would point, and the name keeps .conf. The intent itself only goes out where
        // androidx.core's FileProvider can match the path: its belongsToRoot compares with '/',
        // which never matches a canonical Windows path, so under Robolectric on Windows the app
        // reports failure instead (and the button's snackbar says so).
        scrollTo(hasText(string(R.string.config_file)))
        tapText(string(R.string.config_file))
        assertEquals(Fixtures.CONFIG_TEXT, File(app.cacheDir, "configs/alice.conf").readText())
        if (System.getProperty("os.name")!!.contains("windows", ignoreCase = true)) {
            // The button says the hand-over failed, and the snackbar lies over the row of buttons
            // at the bottom edge; wait for it to leave before pressing anything there again.
            awaitText(string(R.string.config_failed))
            compose.waitUntil(20_000) { !shown(string(R.string.config_failed)) }
        } else {
            // The sheet is what gets started, and the grant rides on it: whoever the user picks
            // must be allowed to read the file the inner intent points at.
            val chooser = shadowOf(app).nextStartedActivity!!
            val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            assertEquals(Intent.ACTION_SEND, send.action)
            assertEquals("application/octet-stream", send.type)
            val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
            assertTrue("URI path must end with .conf, got $uri", uri.lastPathSegment!!.endsWith(".conf"))
            assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertTrue(chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals(uri, chooser.clipData!!.getItemAt(0).uri)
        }

        // And the clipboard, marked as sensitive.
        scrollTo(hasText(string(R.string.config_copy)))
        tapText(string(R.string.config_copy))
        val clip = app.getSystemService(ClipboardManager::class.java).primaryClip!!
        assertEquals(Fixtures.CONFIG_TEXT, clip.getItemAt(0).text.toString())
        assertEquals(true, clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))

        // The text itself, only on request.
        scrollTo(hasText(string(R.string.config_show)))
        tapText(string(R.string.config_show))
        verify { compose.onNodeWithText(string(R.string.config_show)).assertDoesNotExist() }
        verify { compose.onNodeWithText("PrivateKey", substring = true).assertExists() }
        compose.screenshot("07-config-text")
    }

    @Test
    fun `with no VPN and no answer the list says what to do`() {
        // An address no resolver knows: the answer is an instant "no such host", not a SYN that hangs.
        showApp(MemorySettingsStore(PanelSettings("http://panel.invalid:51821/", Fixtures.LOGIN, Fixtures.PASSWORD)))
        awaitText(string(R.string.clients_vpn_required), timeoutMillis = 20_000)
        compose.screenshot("08-vpn-required")
    }

    @Test
    fun `the settings lead to the about screen, its licences and the version, and back`() {
        showApp()
        awaitText("alice")
        tapDescription(string(R.string.settings))
        awaitText(string(R.string.settings_title))
        // The entry sits at the bottom of the scrollable form.
        scrollTo(hasText(string(R.string.about_entry)))
        tapText(string(R.string.about_entry))
        awaitText(string(R.string.about_title))
        verify {
            compose.onNodeWithText(app.getString(R.string.about_version_fmt, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
                .assertIsDisplayed()
        }
        verify { compose.onNodeWithText("OkHttp").assertIsDisplayed() }
        compose.screenshot("12-about")
        // The licence itself is behind the button and opens whole, straight from apache.org's copy.
        tapText(string(R.string.about_license_show))
        verify { compose.onNode(hasText("TERMS AND CONDITIONS", substring = true)).assertExists() }
        compose.screenshot("13-about-license")
        tapDescription(string(R.string.back))
        awaitText(string(R.string.settings_title))
    }

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun string(id: Int): String = app.getString(id)

    /** An assertion, run the same way an action is: settled before and after. */
    private fun verify(block: () -> Unit) = compose.act(block)

    /** A tap on what is actually on the screen: a tap past the window edge lands nowhere silently. */
    private fun tap(node: SemanticsNodeInteraction) = compose.act {
        node.assertIsDisplayed()
        node.performClick()
    }

    private fun tapText(value: String) = tap(compose.onNodeWithText(value))

    private fun tapDescription(value: String) = tap(compose.onNodeWithContentDescription(value))

    private fun longPress(node: SemanticsNodeInteraction) = compose.act { node.performTouchInput { longClick() } }

    /** Puts the text in the field in one step; see [ComposeTestRule.setText] for why not the keyboard imitation. */
    private fun type(node: SemanticsNodeInteraction, text: String) = compose.setText(node, text)

    private fun replaceIn(node: SemanticsNodeInteraction, text: String) = compose.setText(node, text)
    /**
     * Brings what matches [matcher] into view. Any scrollable will do — the lazy list answers with
     * a jump-to-index, an ordinary column only with a scroll-by — so each candidate is tried in
     * turn, and success means the target is on the screen, not merely inside some container.
     */
    private fun scrollTo(matcher: SemanticsMatcher) = compose.act {
        val containers = compose.onAllNodes(hasScrollAction())
        for (index in 0 until containers.fetchSemanticsNodes().size) {
            try {
                containers[index].performScrollToNode(matcher)
                compose.onNode(matcher).assertIsDisplayed()
                return@act
            } catch (e: AssertionError) {
                // Not this container, or what we look for is still off the screen.
            }
        }
        compose.onNode(matcher).assertIsDisplayed()
    }

    private var textColour: Color? = null

    private fun showApp(settings: PanelSettingsStore = store) {
        val container = AppContainer(app, settings)
        runBlocking {
            container.warmUp()
            withTimeout(5_000) { container.configured.first { it != null } }
        }
        compose.setContent {
            AwgPanelTheme {
                textColour = MaterialTheme.colorScheme.onBackground
                AppRoot(container)
            }
        }
    }

    /** The colour a text on the screen is drawn in. */
    private fun colourOf(text: String): Color? {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.act {
            compose.onNodeWithText(text, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        }
        return layouts.singleOrNull()?.layoutInput?.style?.color
    }

    /** Whether the text (or the content description) is on the screen, after whatever the panel answered has been handled. */
    private fun shown(value: String, onDescription: Boolean = false): Boolean {
        compose.forceSettle()
        shadowOf(Looper.getMainLooper()).idle()
        val nodes = if (onDescription) compose.onAllNodesWithContentDescription(value) else compose.onAllNodesWithText(value)
        return nodes.fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitText(value: String, timeoutMillis: Long = 10_000, onDescription: Boolean = false) {
        compose.waitUntil(timeoutMillis) { shown(value, onDescription) }
    }

    /**
     * Every text on the screen sits on one line and is shown whole: the row layout of the list must
     * not break an address into characters or shave the end off a value.
     *
     * [except] are left alone entirely, [mayWrap] may take more than one line but still have to be
     * shown whole.
     */
    private fun assertEveryTextWhole(except: Set<String> = emptySet(), mayWrap: Set<String> = emptySet()) {
        val broken = mutableListOf<String>()
        compose.act {
            // The unmerged tree: a row merges its texts into one node for accessibility, and each
            // text has to be looked at on its own.
            val nodes = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
            for (index in 0 until nodes.fetchSemanticsNodes().size) {
                val layouts = mutableListOf<TextLayoutResult>()
                nodes[index].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                for (layout in layouts) {
                    val text = layout.layoutInput.text.text
                    if (text in except) continue
                    when {
                        layout.lineCount != 1 && text !in mayWrap -> broken += "'$text' is on ${layout.lineCount} lines"
                        layout.multiParagraph.didExceedMaxLines -> broken += "'$text' loses its end"
                        (0 until layout.lineCount).any { layout.isLineEllipsized(it) } -> broken += "'$text' is ellipsized"
                        (0 until layout.lineCount).any { layout.getLineRight(it) > layout.size.width + 0.5f } -> broken += "'$text' runs past its box"
                        layout.didOverflowHeight -> broken += "'$text' is taller than its box"
                    }
                }
            }
        }
        assertTrue("Broken text: ${broken.joinToString("; ")}", broken.isEmpty())
    }

    /** Scrolls the client into view and keeps a finger on it: the menu with the actions opens. */
    private fun openActions(name: String) {
        scrollTo(hasText(name))
        longPress(compose.onNodeWithText(name))
        awaitText(string(R.string.action_rename))
    }
}
