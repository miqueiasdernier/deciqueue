package deciqueue.app

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import deciqueue.v1.Actions
import deciqueue.v1.AppConnection
import deciqueue.v1.AppState
import deciqueue.v1.Card
import deciqueue.v1.ConnectionStatus
import deciqueue.v1.Kinds
import deciqueue.v1.Queue
import deciqueue.v1.States
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The card on screen holds while the queue moves: new cards arrive (eight at
 * once, more urgent), the client reorders the queue and puts another card on
 * the desk, a second client brings a card due now. The cover or the opened
 * card stays the same, and so does the text being typed or the recording in
 * progress; the changes apply when the person acts or closes the card.
 */
@RunWith(AndroidJUnit4::class)
class DeskStabilityTest {
    init {
        // A busy test machine can keep Compose from settling within the default wait; waiting
        // longer changes nothing that is checked.
        androidx.test.espresso.IdlingPolicies.setIdlingResourceTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        androidx.test.espresso.IdlingPolicies.setMasterPolicyTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
    }

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var state by mutableStateOf(UiState())
    private val done = mutableListOf<String>()
    private var now = 10_000L

    private val desk = object : DeskActions {
        override fun pick(c: DeskCard?) {}
        override fun presented(c: DeskCard) {}
        override fun answerOption(c: DeskCard, optionId: String) { done += "answer ${c.card.id} $optionId" }
        override fun answerText(c: DeskCard, text: String, fromAudio: Boolean) { done += "text ${c.card.id} $text${if (fromAudio) " [audio]" else ""}" }
        override fun skip(c: DeskCard) { done += "skip ${c.card.id}" }
        override fun snooze(c: DeskCard, minutes: Int) { done += "snooze ${c.card.id}" }
        override fun mark(c: DeskCard) {}
        override fun openLink(c: DeskCard) {}
        override fun requestContext(c: DeskCard, text: String, fromAudio: Boolean) {}
        override fun transcribe(c: DeskCard, audio: ByteArray, contentType: String, done: (Result<String>) -> Unit) = done(Result.success("falado"))
    }

    private fun card(id: String, urgency: String = "week", kind: String = Kinds.OPEN) =
        Card(id = id, ref = "D-$id", question = "Pergunta $id?", context = "Resumo $id.", kind = kind, status = States.OPEN, urgency = urgency, version = 1)

    private fun connection(id: String, cards: List<Card>, onDesk: String?) = AppConnection(
        id = id, relay = "https://relay.example.com", mailbox = "m-$id", key = "", appToken = "t",
        status = ConnectionStatus.ACTIVE, clientName = "Cliente $id",
        actions = listOf(Actions.SKIP, Actions.SNOOZE, Actions.MARK, Actions.REQUEST_CONTEXT),
        cards = cards.associateBy { it.id }, queue = Queue(order = cards.map { it.id }, onDesk = onDesk),
    )

    private val first = listOf(card("1"), card("2"), card("3"))

    /** Eight session cards at once, more urgent, the client's new order with one of them on the desk, and a second client's card due now. */
    private fun rush() {
        val eight = (11..18).map { card("$it", urgency = "today") }
        state = UiState(app = AppState(connections = listOf(
            connection("a", eight + first.reversed(), onDesk = "11"),
            connection("b", listOf(card("90", urgency = "now")), onDesk = "90"),
        )))
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitForIdle()
    }

    @Before fun setUp() {
        val i = InstrumentationRegistry.getInstrumentation()
        i.uiAutomation.grantRuntimePermission(i.targetContext.packageName, Manifest.permission.RECORD_AUDIO)
        state = UiState(app = AppState(connections = listOf(connection("a", first, onDesk = "1"))))
        rule.setContent {
            CompositionLocalProvider(LocalRecorder provides { VoiceFieldTest.FakeRecorder() }, LocalVoiceClock provides { now }) {
                MaterialTheme { Surface(Modifier.fillMaxSize()) { DeskScreen(state, desk) } }
            }
        }
        rule.onNodeWithTag("question", useUnmergedTree = true).assertTextEquals("Pergunta 1?")
    }

    @Test fun theCoverStaysWhileCardsArriveAndTheQueueIsReordered() {
        rush()
        rule.onNodeWithTag("question", useUnmergedTree = true).assertTextEquals("Pergunta 1?")
        rule.onNodeWithTag("queue-news").assertIsDisplayed()
        // The person asks for the news: now the queue applies.
        rule.onNodeWithTag("queue-news").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("question", useUnmergedTree = true).assertTextEquals("Pergunta 90?")
    }

    @Test fun theOpenedCardAndItsDraftStayAndTheAnswerGoesToIt() {
        rule.onNodeWithTag("bar-details").performClick()
        rule.onNodeWithTag("answer-text", useUnmergedTree = true).performScrollTo().performTextInput("meu rascunho")
        rush()
        rule.onNodeWithTag("details-question").assertTextEquals("Pergunta 1?")
        rule.onNodeWithTag("answer-text", useUnmergedTree = true).assertTextContains("meu rascunho", substring = true)
        rule.onNodeWithTag("send-text").performScrollTo().performClick()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(listOf("text 1 meu rascunho"), done)
    }

    @Test fun closingTheOpenedCardKeepsTheDraftAndAppliesTheQueue() {
        rule.onNodeWithTag("bar-details").performClick()
        rule.onNodeWithTag("answer-text", useUnmergedTree = true).performScrollTo().performTextInput("meu rascunho")
        rush()
        rule.onNodeWithTag("close-details").performScrollTo().performClick()
        rule.waitForIdle()
        // Closed: the queue applies now.
        rule.onNodeWithTag("question", useUnmergedTree = true).assertTextEquals("Pergunta 90?")
        // Card 1 comes back later: its draft is still there.
        state = UiState(app = AppState(connections = listOf(connection("a", first, onDesk = "1"))))
        rule.waitForIdle()
        rule.onNodeWithTag("question", useUnmergedTree = true).assertTextEquals("Pergunta 1?")
        rule.onNodeWithTag("bar-details").performClick()
        rule.onNodeWithTag("answer-text", useUnmergedTree = true).performScrollTo().assertTextContains("meu rascunho", substring = true)
    }

    @Test fun aRecordingInProgressSurvivesTheRushAndAnswersTheSameCard() {
        rule.onNodeWithTag("bar-details").performClick()
        rule.onNodeWithTag("mic-answer").performScrollTo().performTouchInput { down(center) }
        now += 3_000
        rush()
        rule.onNodeWithTag("voice-answer", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("mic-answer").performTouchInput { up() }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(emptyList<String>(), done)
        rule.onNodeWithTag("answer-text", useUnmergedTree = true).assertTextContains("falado")
        rule.onNodeWithTag("send-text").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("text 1 falado [audio]"), done)
    }
}
