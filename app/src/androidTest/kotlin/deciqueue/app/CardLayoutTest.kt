package deciqueue.app

import android.graphics.Rect
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import deciqueue.v1.Actions
import deciqueue.v1.AppConnection
import deciqueue.v1.Card
import deciqueue.v1.CardLink
import deciqueue.v1.CardOption
import deciqueue.v1.ConnectionStatus
import deciqueue.v1.Kinds
import deciqueue.v1.States
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith
import java.io.File

/**
 * The opened card and the cover, on the device as it is set up: screen size,
 * navigation mode and font scale come from the device, and
 * scripts/ui-matrix.sh runs this class across them. Every control of the
 * opened card must end up whole inside the safe area (out of the status bar,
 * the navigation bar or gesture area, the display cutout and the keyboard)
 * once scrolled to; the cover must have nothing to scroll and nothing that
 * answers. A screenshot of each case is saved for the report.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@RunWith(AndroidJUnit4::class)
class CardLayoutTest {
    init {
        // A busy test machine can keep Compose from settling within the default wait; waiting
        // longer changes nothing that is checked.
        androidx.test.espresso.IdlingPolicies.setIdlingResourceTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        androidx.test.espresso.IdlingPolicies.setMasterPolicyTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
    }

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val name = TestName()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val config = InstrumentationRegistry.getArguments().getString("config") ?: "local"
    /** The navigation mode the matrix set (gestural or threebutton); a run that says it has one must have one. */
    private val nav = InstrumentationRegistry.getArguments().getString("nav")

    private val longText = List(12) { "Contexto longo, linha ${it + 1}: o que está em jogo, o que foi encontrado e o que cada opção implica." }
        .joinToString(" ")

    private val connection = AppConnection(
        id = "c1", relay = "https://relay.example.com", mailbox = "m1", key = "", appToken = "t",
        status = ConnectionStatus.ACTIVE, clientName = "Cliente de teste",
        actions = listOf(Actions.SKIP, Actions.SNOOZE, Actions.MARK, Actions.REQUEST_CONTEXT, Actions.OPEN_LINK),
    )

    private fun card(kind: String, options: List<CardOption>) = DeskCard(
        connection,
        Card(
            id = "k1", ref = "T-1", front = "Frente de teste", question = "Qual caminho seguimos para a entrega de amanhã, considerando tudo o que está no contexto?",
            context = longText, kind = kind, options = options, urgency = "today", status = States.ON_DESK, version = 1,
            blocks = "A publicação da próxima versão", authorizes = "Só o caminho escolhido",
            link = CardLink(url = "https://example.com/plano", label = "O plano", readMinutes = 5, protected = true),
        ),
    )

    private val choice = card(Kinds.CHOICE, (1..5).map {
        CardOption(id = "$it", label = "Opção $it com um rótulo de tamanho realista", consequence = "O que acontece se a opção $it for escolhida, em uma frase.", recommended = it == 1)
    })
    private val yesNo = card(Kinds.YES_NO, listOf(CardOption(id = "yes", label = "Sim"), CardOption(id = "no", label = "Não")))

    private val detailButtons = listOf("open-link", "open-link-once", "answer-text", "mic-answer", "send-text", "skip", "snooze-1h", "snooze", "snooze-1d", "mark", "ask-context", "close-details", "back-to-desk")

    /**
     * The test activity as the app runs on Android 15: drawn edge to edge
     * (bars and keyboard over the content, insets reported) and resized for
     * the keyboard, as the manifest asks for MainActivity. On older Android
     * this reproduces what an Android 15 phone does.
     */
    private fun edgeToEdge() = rule.runOnUiThread {
        WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false)
        rule.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    /**
     * Fails when the device shows no navigation bar although the run is for
     * one: an emulator without a navigation bar (qemu.hw.mainkeys=1) reports
     * no inset at the bottom and would pass every case without testing it.
     */
    private fun assertNavigationBarPresent() {
        if (nav == null) return
        val root = rule.activity.window.decorView
        val bar = WindowInsetsCompat.toWindowInsetsCompat(root.rootWindowInsets, root)
            .getInsetsIgnoringVisibility(WindowInsetsCompat.Type.navigationBars())
        assertTrue("[$config] the device shows no navigation bar ($nav): this run would not test it", bar.bottom > 0 || bar.left > 0 || bar.right > 0)
    }

    /**
     * Dismisses "isn't responding" dialogs of other apps (the launcher or the
     * system UI after an emulator boot): they cover the screen and would fail
     * a case that has nothing to do with them.
     */
    private fun dismissSystemDialogs() {
        repeat(5) {
            val wait = device.findObject(By.res("android:id/aerr_wait")) ?: device.findObject(By.text("Wait")) ?: return
            try { wait.click() } catch (_: androidx.test.uiautomator.StaleObjectException) {} // it left by itself
            device.waitForIdle()
        }
    }

    private fun open(c: DeskCard) {
        dismissSystemDialogs()
        edgeToEdge()
        assertNavigationBarPresent()
        rule.setContent {
            MaterialTheme { Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) { OpenedCard(c, DetailsActions(backToDesk = {}, transcribe = { _, _, _, done -> done(Result.success("ok")) }), leave = { it() }, onClose = {}) } }
        }
        rule.waitForIdle()
        device.waitForIdle()
    }

    /** The screen minus the system bars, the cutout and the keyboard, in screen pixels. */
    private fun safeArea(): Rect {
        val root = rule.activity.window.decorView
        val bars = WindowInsetsCompat.toWindowInsetsCompat(root.rootWindowInsets, root)
            .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val ime = WindowInspector.getGlobalWindowViews().maxOfOrNull { v: View ->
            v.rootWindowInsets?.let { WindowInsetsCompat.toWindowInsetsCompat(it, v).getInsets(WindowInsetsCompat.Type.ime()).bottom } ?: 0
        } ?: 0
        val at = IntArray(2).also { root.getLocationOnScreen(it) }
        return Rect(at[0] + bars.left, at[1] + bars.top, at[0] + root.width - bars.right, at[1] + root.height - maxOf(bars.bottom, ime))
    }

    /** The keyboard's height as each window sees it (the focused dialog's is the one that counts). */
    private fun imeInsets(): List<Int> = WindowInspector.getGlobalWindowViews().map { v: View ->
        v.rootWindowInsets?.let { WindowInsetsCompat.toWindowInsetsCompat(it, v).getInsets(WindowInsetsCompat.Type.ime()).bottom } ?: 0
    }

    /** Waits until the keyboard is up and its height stopped changing (its animation is over). */
    private fun awaitKeyboardSettled() {
        var last = -1; var same = 0
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until && same < 4) {
            val now = imeInsets().maxOrNull() ?: 0
            if (now > 0 && now == last) same++ else same = 0
            last = now
            Thread.sleep(250)
        }
        rule.waitForIdle()
        device.waitForIdle()
    }

    private fun shots(): File? = instrumentation.targetContext.getExternalFilesDir("ui-shots")

    /** Scrolls the control into view and checks it is whole and inside the safe area. */
    private fun assertWhole(tag: String) {
        // UiAutomator reads the accessibility tree, which can lag behind a scroll on a busy
        // device: scroll again and look again before calling it missing. What is checked
        // once found does not change.
        var seen: androidx.test.uiautomator.UiObject2? = null
        for (attempt in 1..3) {
            rule.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo()
            rule.waitForIdle()
            device.waitForIdle()
            // A missed accessibility event leaves UiAutomator reading nodes from before the
            // scroll (seen in a run: an option above the top of the scroll area). Read afresh.
            // Setting the service info again clears UiAutomation's node cache (any Android version).
            if (attempt > 1) instrumentation.uiAutomation.let { ua -> ua.serviceInfo = ua.serviceInfo }
            seen = device.wait(Until.findObject(By.res(tag)), 5_000)
            if (seen != null) break
        }
        val size = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().size
        val found = seen ?: run {
            val card = device.findObject(By.res("details-card"))?.visibleBounds
            // What UiAutomator saw, for the report.
            runCatching { device.dumpWindowHierarchy(File(shots(), "$config-${name.methodName}-$tag.xml")) }
            fail("[$config] $tag is not on screen (card at $card, safe area ${safeArea()}, keyboard per window ${imeInsets()})"); return
        }
        val b = found.visibleBounds
        val safe = safeArea()
        assertTrue("[$config] $tag is cut: sees ${b.width()}x${b.height()} of ${size.width}x${size.height}",
            b.width() >= size.width - 2 && b.height() >= size.height - 2)
        assertTrue("[$config] $tag at $b leaves the safe area $safe", safe.contains(b))
    }

    @Test fun openedChoiceCardShowsEveryControlWhole() {
        open(choice)
        (choice.card.options.map { "option-${it.id}" } + detailButtons).forEach(::assertWhole)
    }

    @Test fun openedYesNoCardShowsEveryControlWhole() {
        open(yesNo)
        (listOf("option-no", "option-yes", "open-link", "skip", "snooze-1h", "snooze", "snooze-1d", "mark", "ask-context", "close-details")).forEach(::assertWhole)
    }

    @Test fun withTheKeyboardOpenTheTextAnswerAndCloseStayWhole() {
        open(card(Kinds.OPEN, emptyList()))
        rule.onNodeWithTag("answer-text", useUnmergedTree = true).performScrollTo().performClick()
        device.wait(Until.hasObject(By.pkg("com.google.android.inputmethod.latin")), 5_000)
        awaitKeyboardSettled()
        listOf("answer-text", "mic-answer", "send-text", "close-details").forEach(::assertWhole)
    }

    @Test fun contextRequestFieldAndItsButtonStayWhole() {
        open(choice)
        rule.onNodeWithTag("ask-context", useUnmergedTree = true).performScrollTo().performClick()
        rule.waitForIdle()
        listOf("context-text", "mic-context", "send-context", "close-details").forEach(::assertWhole)
    }

    @Test fun coverHasNothingToScrollAndNothingThatAnswers() {
        dismissSystemDialogs()
        rule.setContent {
            MaterialTheme { Box(Modifier.size(360.dp, 420.dp).testTag("cover-host")) { CardCover(choice) } }
        }
        rule.waitForIdle()
        val inCover = hasAnyAncestor(hasTestTag("card-cover"))
        val answering = SemanticsMatcher("answers") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.let { it.startsWith("option-") || it == "write-answer" || it == "answer-text" } == true
        }
        assertEquals("the cover scrolls", 0, rule.onAllNodes(hasScrollAction() and (inCover or hasTestTag("card-cover")), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals("the cover has buttons", 0, rule.onAllNodes(hasClickAction() and inCover, useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals("the cover answers", 0, rule.onAllNodes(answering, useUnmergedTree = true).fetchSemanticsNodes().size)
        rule.onNodeWithTag("question", useUnmergedTree = true).fetchSemanticsNode()
        // Large letters may leave no room for a whole sentence; the normal ones do.
        val summary = rule.onAllNodes(hasTestTag("cover-summary"), useUnmergedTree = true).fetchSemanticsNodes()
            .map { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text } }
        assertTrue("an empty summary", summary.none { it.isBlank() })
        if (rule.activity.resources.configuration.fontScale <= 1f) assertEquals("the summary is missing", 1, summary.size)
    }

    @After fun screenshot() {
        val dir = shots() ?: return
        device.takeScreenshot(File(dir, "$config-${name.methodName}.png"))
    }
}
