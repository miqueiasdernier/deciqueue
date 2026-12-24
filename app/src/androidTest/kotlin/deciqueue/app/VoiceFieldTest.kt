package deciqueue.app

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import deciqueue.v1.Actions
import deciqueue.v1.AppConnection
import deciqueue.v1.Card
import deciqueue.v1.ConnectionStatus
import deciqueue.v1.Kinds
import deciqueue.v1.States
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The microphone of the free-text fields, with a fake recorder and a clock
 * moved by hand: hold and release transcribes, sliding up locks (then
 * Transcrever or Descartar), sliding aside cancels, a tap is too short. The
 * transcription goes into the field and is never sent by itself: the person
 * edits it and taps the button, and it goes marked as from audio.
 */
@RunWith(AndroidJUnit4::class)
class VoiceFieldTest {
    init {
        // A busy test machine can keep Compose from settling within the default wait; waiting
        // longer changes nothing that is checked.
        androidx.test.espresso.IdlingPolicies.setIdlingResourceTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        androidx.test.espresso.IdlingPolicies.setMasterPolicyTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
    }

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var now = 10_000L
    private var recorder = FakeRecorder()
    private val sent = mutableListOf<Triple<String, String, Boolean>>()
    private val heard = mutableListOf<Int>()
    private var pending: (((Result<String>) -> Unit) -> Unit)? = null
    private var reply: Result<String> = Result.success("pode seguir com a opção dois")

    class FakeRecorder(private val loudness: Float = 0.6f) : Recorder {
        var started = 0; var cancelled = 0; var stopped = 0
        override fun start(): Boolean { started++; return true }
        override fun level() = loudness
        override fun stop(): ByteArray { stopped++; return ByteArray(4096) { 7 } }
        override fun cancel() { cancelled++ }
    }

    private val connection = AppConnection(
        id = "c1", relay = "https://relay.example.com", mailbox = "m1", key = "", appToken = "t",
        status = ConnectionStatus.ACTIVE, clientName = "Cliente de teste",
        actions = listOf(Actions.SKIP, Actions.REQUEST_CONTEXT),
    )
    private val card = DeskCard(connection, Card(id = "k1", ref = "T-1", question = "O que fazemos?", kind = Kinds.OPEN, status = States.ON_DESK, version = 1))

    @Before fun setUp() {
        val i = InstrumentationRegistry.getInstrumentation()
        i.uiAutomation.grantRuntimePermission(i.targetContext.packageName, Manifest.permission.RECORD_AUDIO)
        rule.setContent {
            CompositionLocalProvider(LocalRecorder provides { recorder }, LocalVoiceClock provides { now }) {
                MaterialTheme {
                    Surface(Modifier.fillMaxSize()) {
                        OpenedCard(card, DetailsActions(
                            answerText = { _, t, audio -> sent += Triple("answer", t, audio) },
                            requestContext = { _, t, audio -> sent += Triple("context", t, audio) },
                            transcribe = { _, audio, _, done -> heard += audio.size; pending?.invoke(done) ?: done(reply) },
                        ), leave = { it() }, onClose = {})
                    }
                }
            }
        }
    }

    private fun mic() = rule.onNodeWithTag("mic-answer").performScrollTo()

    @Test fun holdingRecordsWithClockAndWaveAndReleasingFillsTheField() {
        mic().performTouchInput { down(center) }
        now += 3_200
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithTag("voice-answer", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("voice-clock", useUnmergedTree = true).assertTextEquals("0:03")
        rule.onNodeWithTag("voice-wave", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("voice-lock-hint", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("mic-answer").performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(listOf(4096), heard)
        assertTrue("nothing is sent before the person reads it", sent.isEmpty())
        rule.onNodeWithTag("answer-text", useUnmergedTree = true).assertTextContains("pode seguir com a opção dois")
        rule.onNodeWithTag("voice-hint", useUnmergedTree = true).assertTextEquals("Confira o texto antes de enviar.")
        rule.onNodeWithTag("send-text").performScrollTo().performClick()
        assertEquals(listOf(Triple("answer", "pode seguir com a opção dois", true)), sent)
        assertEquals(1, recorder.stopped)
    }

    @Test fun slidingUpLocksAndTranscreverFillsTheField() {
        mic().performTouchInput { down(center); moveBy(Offset(0f, -300f)) }
        rule.waitForIdle()
        // The mic gives way to Transcrever and Descartar: the finger lifts anywhere.
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
        // Locked: the finger is off and it keeps recording.
        assertTrue(sent.isEmpty())
        rule.onNodeWithTag("voice-discard", useUnmergedTree = true).assertIsDisplayed()
        now += 5_000
        rule.onNodeWithTag("voice-send", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertTrue("nothing is sent before the person reads it", sent.isEmpty())
        rule.onNodeWithTag("answer-text", useUnmergedTree = true).assertTextContains("pode seguir com a opção dois")
        rule.onNodeWithTag("voice-hint", useUnmergedTree = true).assertTextEquals("Confira o texto antes de enviar.")
        rule.onNodeWithTag("send-text").performScrollTo().performClick()
        assertEquals(listOf(Triple("answer", "pode seguir com a opção dois", true)), sent)
    }

    @Test fun lockedDescartarDropsIt() {
        mic().performTouchInput { down(center); moveBy(Offset(0f, -300f)) }
        rule.waitForIdle()
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
        now += 5_000
        rule.onNodeWithTag("voice-discard", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertTrue(sent.isEmpty() && heard.isEmpty())
        assertEquals(1, recorder.cancelled)
        rule.onNodeWithTag("answer-text", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun slidingAsideCancels() {
        mic().performTouchInput { down(center) }
        now += 2_000
        rule.onNodeWithTag("mic-answer").performTouchInput { moveBy(Offset(-400f, 0f)) }
        rule.waitForIdle()
        rule.onNodeWithTag("mic-answer").performTouchInput { up() }
        rule.waitForIdle()
        assertTrue(sent.isEmpty() && heard.isEmpty())
        assertEquals(1, recorder.cancelled)
        rule.onNodeWithTag("voice-hint", useUnmergedTree = true).assertTextEquals("Gravação descartada.")
    }

    @Test fun aTapIsTooShort() {
        mic().performTouchInput { down(center); up() }
        rule.waitForIdle()
        assertTrue(sent.isEmpty() && heard.isEmpty())
        rule.onNodeWithTag("voice-hint", useUnmergedTree = true).assertTextEquals("Segure o microfone enquanto fala.")
    }

    @Test fun aFailedTranscriptionSendsNothingAndSaysWhy() {
        reply = Result.failure(java.io.IOException("Sem conexão com o relé. Tente de novo ou escreva."))
        mic().performTouchInput { down(center) }
        now += 2_000
        rule.onNodeWithTag("mic-answer").performTouchInput { up() }
        rule.waitForIdle()
        assertTrue(sent.isEmpty())
        rule.onNodeWithTag("voice-hint", useUnmergedTree = true).assertTextEquals("Sem conexão com o relé. Tente de novo ou escreva.")
    }

    @Test fun silenceIsNotSent() {
        recorder = FakeRecorder(loudness = 0.005f)
        mic().performTouchInput { down(center) }
        now += 3_000
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithTag("mic-answer").performTouchInput { up() }
        rule.waitForIdle()
        assertTrue(sent.isEmpty() && heard.isEmpty())
        rule.onNodeWithTag("voice-hint", useUnmergedTree = true).assertTextEquals("Não ouvi sua voz. Fale mais perto do microfone ou escreva.")
    }

    @Test fun theContextRequestHasItsOwnMic() {
        rule.onNodeWithTag("ask-context").performScrollTo().performClick()
        rule.onNodeWithTag("mic-context").performScrollTo().performTouchInput { down(center) }
        now += 2_000
        rule.onNodeWithTag("mic-context").performTouchInput { up() }
        rule.waitForIdle()
        assertTrue(sent.isEmpty())
        rule.onNodeWithTag("context-text", useUnmergedTree = true).assertTextContains("pode seguir com a opção dois")
        rule.onNodeWithTag("send-context").performScrollTo().performClick()
        assertEquals(listOf(Triple("context", "pode seguir com a opção dois", true)), sent)
    }

    private fun speak(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo().performTouchInput { down(center) }
        now += 2_000
        rule.onNodeWithTag(tag).performTouchInput { up() }
        rule.waitForIdle()
    }

    @Test fun theTranscriptionJoinsWhatIsWrittenAndCanBeEdited() {
        val field = rule.onNodeWithTag("answer-text", useUnmergedTree = true)
        field.performScrollTo().performTextInput("Sim, mas")
        speak("mic-answer")
        field.assertTextContains("Sim, mas pode seguir com a opção dois")
        // The cursor is at the end: typing goes on from there.
        field.performTextInput(" amanhã")
        rule.onNodeWithTag("send-text").performScrollTo().performClick()
        assertEquals(listOf(Triple("answer", "Sim, mas pode seguir com a opção dois amanhã", true)), sent)
    }

    @Test fun clearingTheTranscriptionAndTypingIsNotAudio() {
        speak("mic-answer")
        val field = rule.onNodeWithTag("answer-text", useUnmergedTree = true)
        field.performTextClearance()
        field.performTextInput("não")
        rule.onNodeWithTag("send-text").performScrollTo().performClick()
        assertEquals(listOf(Triple("answer", "não", false)), sent)
    }

    @Test fun nothingCanBeSentWhileRecordingOrTranscribing() {
        var finish: ((Result<String>) -> Unit)? = null
        pending = { finish = it }
        rule.onNodeWithTag("answer-text", useUnmergedTree = true).performScrollTo().performTextInput("Sim, mas")
        mic().performTouchInput { down(center) }
        now += 2_000
        rule.waitForIdle()
        rule.onNodeWithTag("send-text").assertIsNotEnabled()
        rule.onNodeWithTag("mic-answer").performTouchInput { up() }
        rule.waitForIdle()
        rule.onNodeWithTag("voice-busy", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("send-text").assertIsNotEnabled()
        rule.runOnUiThread { finish!!(reply) }
        rule.waitForIdle()
        rule.onNodeWithTag("send-text").assertIsEnabled()
    }
}
