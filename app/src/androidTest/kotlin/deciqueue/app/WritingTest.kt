package deciqueue.app

import android.Manifest
import android.content.pm.PackageManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import deciqueue.v1.Card
import deciqueue.v1.Kinds
import deciqueue.v1.States
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith
import java.io.File

/**
 * Writing with the keyboard open, on the whole app screen: every text field
 * must be whole above the keyboard, with its microphone and its button, when
 * it opens and while the text grows. Nothing here scrolls once the field is
 * open: the app has to do it. A screenshot of each step is saved.
 */
@RunWith(AndroidJUnit4::class)
class WritingTest {
    init {
        androidx.test.espresso.IdlingPolicies.setIdlingResourceTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        androidx.test.espresso.IdlingPolicies.setMasterPolicyTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
    }

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val name = TestName()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val config = InstrumentationRegistry.getArguments().getString("config") ?: "local"

    private var now = 10_000L
    private val sent = mutableListOf<String>()
    private val actions = object : AppActions by OriginNoop {
        override fun answerText(c: DeskCard, text: String, fromAudio: Boolean) { sent += "answer $text $fromAudio" }
        override fun requestContext(c: DeskCard, text: String, fromAudio: Boolean) { sent += "context $text $fromAudio" }
        override fun transcribe(c: DeskCard, audio: ByteArray, contentType: String, done: (Result<String>) -> Unit) = done(Result.success("quanto custa por mês"))
        override fun transcribeOn(connectionId: String, audio: ByteArray, contentType: String, done: (Result<String>) -> Unit) =
            done(Result.success("https, dois pontos, barra, barra, relay ponto example ponto com."))
    }

    private val short = Card(id = "s", ref = "D-1", question = "Seguimos?", context = "Resumo curto.", kind = Kinds.OPEN, status = States.ON_DESK, version = 1)
    private val long = FormattingCards.plain.copy(context = List(4) { FormattingCards.plain.context }.joinToString("\n\n"))

    private fun show(vararg cards: Card) {
        rule.runOnUiThread {
            WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false)
            rule.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        val state = FormattingCards.state(*cards)
        rule.setContent {
            CompositionLocalProvider(LocalRecorder provides { VoiceFieldTest.FakeRecorder() }, LocalVoiceClock provides { now }) {
                MaterialTheme { Surface(Modifier.fillMaxSize()) { AppScreen(state, actions, emptyList(), onFix = {}) } }
            }
        }
        rule.waitForIdle()
    }

    private fun insets() = rule.activity.window.decorView.let { WindowInsetsCompat.toWindowInsetsCompat(it.rootWindowInsets, it) }

    private fun awaitKeyboard() {
        var last = -1; var same = 0
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until && same < 4) {
            val h = insets().getInsets(WindowInsetsCompat.Type.ime()).bottom
            if (h > 0 && h == last) same++ else same = 0
            last = h
            // The test clock only moves when asked: without this the app never gets to react.
            rule.waitForIdle()
            Thread.sleep(200)
        }
        assertTrue("[$config] the keyboard did not open", last > 0)
        rule.waitForIdle()
    }

    /** Whole, inside its scroll area and above the keyboard, without scrolling to it. */
    private fun assertInSight(scroll: String, vararg tags: String) {
        rule.waitForIdle()
        val d = rule.density.density
        val area = rule.onNodeWithTag(scroll).fetchSemanticsNode().boundsInRoot
        val bottom = rule.activity.window.decorView.height - insets().getInsets(WindowInsetsCompat.Type.ime()).bottom
        for (tag in tags) {
            val b = rule.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot()
            val top = b.top.value * d; val end = b.bottom.value * d
            assertTrue("[$config] $tag ($top..$end) is outside the visible area (${area.top}..${minOf(area.bottom, bottom.toFloat())})",
                top >= area.top - 1 && end <= minOf(area.bottom, bottom.toFloat()) + 1)
        }
    }

    private fun shot(step: String) {
        device.waitForIdle()
        Thread.sleep(500)
        device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir("ui-shots") ?: return, "$config-writing-${name.methodName}-$step.png"))
    }

    private fun writesInSight(scroll: String, field: String, vararg others: String) {
        awaitKeyboard()
        rule.onNodeWithTag(field, useUnmergedTree = true).assertIsFocused()
        assertInSight(scroll, field, *others)
        shot("1-aberto")
        for (line in 1..8) {
            rule.onNodeWithTag(field, useUnmergedTree = true).performTextInput("Linha $line do que falta saber.\n")
            assertInSight(scroll, field, *others)
        }
        shot("2-escrito")
    }

    private fun contextOpens(card: Card) {
        show(card)
        rule.onNodeWithTag("bar-details").performClick()
        rule.onNodeWithTag("ask-context").performScrollTo().performClick()
        writesInSight("details-scroll", "context-text", "mic-context", "send-context")
    }

    @Test fun contextOnAShortCard() = contextOpens(short)
    @Test fun contextOnALongCard() = contextOpens(long)

    private fun answerOpens(card: Card) {
        show(card)
        rule.onNodeWithTag("bar-details").performClick()
        rule.onNodeWithTag("answer-text", useUnmergedTree = true).performScrollTo().performClick()
        writesInSight("details-scroll", "answer-text", "mic-answer", "send-text")
    }

    @Test fun answerOnAShortCard() = answerOpens(short)
    @Test fun answerOnALongCard() = answerOpens(long)

    /** Speaking with the keyboard open: it stays open, nothing moves under the finger, and the text comes to be edited. */
    @Test fun speakingInTheContextFieldKeepsTheKeyboard() {
        instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.RECORD_AUDIO)
        show(long)
        rule.onNodeWithTag("bar-details").performClick()
        rule.onNodeWithTag("ask-context").performScrollTo().performClick()
        awaitKeyboard()
        rule.onNodeWithTag("mic-context").performTouchInput { down(center) }
        now += 2_000
        rule.waitForIdle()
        shot("1-gravando")
        assertTrue("the keyboard closed", insets().isVisible(WindowInsetsCompat.Type.ime()))
        // Still held, neither locked nor cancelled by a layout that moved.
        rule.onNodeWithTag("voice-lock-hint", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("mic-context").performTouchInput { up() }
        rule.waitForIdle()
        assertTrue(sent.isEmpty())
        rule.onNodeWithTag("context-text", useUnmergedTree = true).assertIsFocused().assertTextContains("quanto custa por mês")
        // On a small screen with large letters the note under the field may leave no room for the button; the field wins.
        val height = rule.activity.window.decorView.height - insets().getInsets(WindowInsetsCompat.Type.ime()).bottom
        val roomy = height / rule.density.density > 350
        assertInSight("details-scroll", "context-text", "mic-context", *(if (roomy) arrayOf("send-context") else emptyArray()))
        shot("2-transcrito")
        rule.onNodeWithTag("context-text", useUnmergedTree = true).performTextInput("?")
        // Locked, its two buttons are in sight too.
        rule.onNodeWithTag("mic-context").performTouchInput { down(center); moveBy(Offset(0f, -300f)) }
        rule.waitForIdle()
        assertInSight("details-scroll", "voice-context", "voice-send", "voice-discard")
        shot("3-travado")
        rule.onRoot().performTouchInput { up() }
        rule.onNodeWithTag("voice-discard", useUnmergedTree = true).performClick()
        rule.onNodeWithTag("send-context").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("context quanto custa por mês? true"), sent)
    }

    @Test fun theRelayFieldStaysInSightAndTakesASpokenAddress() {
        instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.RECORD_AUDIO)
        show(short)
        rule.onNodeWithTag("settings").performClick()
        rule.onNodeWithTag("relay", useUnmergedTree = true).performScrollTo().performClick()
        awaitKeyboard()
        assertInSight("settings-screen", "relay", "mic-relay", "new-connection")
        rule.onNodeWithTag("mic-relay").performTouchInput { down(center) }
        now += 2_000
        rule.waitForIdle()
        rule.onNodeWithTag("mic-relay").performTouchInput { up() }
        rule.waitForIdle()
        rule.onNodeWithTag("relay", useUnmergedTree = true).assertTextContains("https://relay.example.com")
        assertInSight("settings-screen", "relay", "mic-relay", "new-connection")
        shot("1-relay")
    }

    /**
     * Refusing the microphone, with the system's own question. It needs an app
     * that has not been allowed yet (a test cannot take its own permission
     * back), so it only runs with -e microphone ask, after
     *   adb shell pm revoke <app> android.permission.RECORD_AUDIO
     */
    @Test fun refusingTheMicrophoneSaysSoAndWritingGoesOn() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("microphone") == "ask")
        assertEquals("the microphone is already allowed", PackageManager.PERMISSION_DENIED,
            instrumentation.targetContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        show(long)
        rule.onNodeWithTag("bar-details").performClick()
        rule.onNodeWithTag("ask-context").performScrollTo().performClick()
        awaitKeyboard()
        fun refuse() {
            val deny = device.wait(Until.findObject(By.res("com.android.permissioncontroller:id/permission_deny_button")), 10_000)
                ?: device.findObject(By.res("com.android.permissioncontroller:id/permission_deny_and_dont_ask_again_button"))
            requireNotNull(deny) { "the system did not ask" }
            shot("0-pergunta")
            deny.click()
            device.wait(Until.gone(By.pkg("com.android.permissioncontroller")), 5_000)
            rule.waitForIdle()
        }
        rule.onNodeWithTag("mic-context").performTouchInput { down(center); up() }
        refuse()
        rule.onNodeWithTag("mic-refused", useUnmergedTree = true).assertExists()
        assertEquals("the microphone stays, to be tried again", 1, rule.onAllNodesWithTag("mic-context").fetchSemanticsNodes().size)
        rule.onNodeWithTag("context-text", useUnmergedTree = true).performClick()
        awaitKeyboard()
        assertInSight("details-scroll", "context-text", "mic-context", "mic-refused", "send-context")
        rule.onNodeWithTag("context-text", useUnmergedTree = true).performTextInput("qual o prazo?")
        shot("1-negado")
        // Asked once more and refused for good: Liberar now leads to the app's page in the system settings.
        rule.onNodeWithTag("mic-allow").performClick()
        val again = device.wait(Until.findObject(By.res("com.android.permissioncontroller:id/permission_deny_and_dont_ask_again_button")), 10_000)
        requireNotNull(again) { "the system did not ask the second time" }.click()
        device.wait(Until.gone(By.pkg("com.android.permissioncontroller")), 5_000)
        rule.waitForIdle()
        rule.onNodeWithTag("mic-allow").performClick()
        assertTrue("the app's settings did not open", device.wait(Until.hasObject(By.pkg("com.android.settings")), 10_000))
        shot("2-ajustes")
        device.pressBack()
        device.wait(Until.gone(By.pkg("com.android.settings")), 5_000)
        rule.onNodeWithTag("send-context").performClick()
        rule.waitForIdle()
        assertEquals(listOf("context qual o prazo? false"), sent)
    }
}
