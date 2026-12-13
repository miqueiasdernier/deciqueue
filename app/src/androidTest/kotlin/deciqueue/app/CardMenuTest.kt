package deciqueue.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import deciqueue.v1.Actions
import deciqueue.v1.AppConnection
import deciqueue.v1.AppState
import deciqueue.v1.Card
import deciqueue.v1.ConnectionStatus
import deciqueue.v1.Queue
import deciqueue.v1.V1Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith

/**
 * The opened card's discreet menu (⋮) deletes a card only after the person
 * confirms, and free text is the default answer on every card (yes/no
 * included) unless the client declares a strict choice.
 */
@RunWith(AndroidJUnit4::class)
class CardMenuTest {
    init {
        androidx.test.espresso.IdlingPolicies.setIdlingResourceTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        androidx.test.espresso.IdlingPolicies.setMasterPolicyTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
    }

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val name = TestName()

    @After fun shot() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val config = InstrumentationRegistry.getArguments().getString("config") ?: "local"
        val dir = instrumentation.targetContext.getExternalFilesDir("ui-shots") ?: return
        androidx.test.uiautomator.UiDevice.getInstance(instrumentation).takeScreenshot(java.io.File(dir, "$config-menu-${name.methodName}.png"))
    }

    private val declined = mutableListOf<String>()
    private val texts = mutableListOf<String>()
    private val options = mutableListOf<String>()

    private val desk = object : DeskActions {
        override fun pick(c: DeskCard?) {}
        override fun presented(c: DeskCard) {}
        override fun answerOption(c: DeskCard, optionId: String) { options += optionId }
        override fun answerText(c: DeskCard, text: String, fromAudio: Boolean) { texts += text }
        override fun skip(c: DeskCard) {}
        override fun snooze(c: DeskCard, minutes: Int) {}
        override fun mark(c: DeskCard) {}
        override fun openLink(c: DeskCard) {}
        override fun requestContext(c: DeskCard, text: String, fromAudio: Boolean) {}
        override fun transcribe(c: DeskCard, audio: ByteArray, contentType: String, done: (Result<String>) -> Unit) = done(Result.failure(Exception()))
        override fun decline(c: DeskCard) { declined += c.card.id }
    }

    private fun card(kind: String, custom: Boolean?) = V1Json.decodeFromString(Card.serializer(), """
        {"id":"dc_1","ref":"D-1","owner":"Bia","front":"Assunto",
         "question":"Publicar hoje?","context":"Resumo.","kind":"$kind",
         "options":[{"id":"yes","label":"Sim"},{"id":"no","label":"Não"}],
         "urgency":"today","effort":"quick","status":"open",${custom?.let { "\"custom_answer\":$it," } ?: ""}"version":3}
    """)

    private fun open(card: Card, actions: List<String> = Actions.optional) {
        val conn = AppConnection(
            id = "a", relay = "https://relay.example.com", mailbox = "m-a", key = "", appToken = "t",
            status = ConnectionStatus.ACTIVE, clientName = "OpenPoet", actions = actions,
            cards = mapOf(card.id to card), queue = Queue(order = listOf(card.id), onDesk = card.id),
        )
        val state = UiState(app = AppState(connections = listOf(conn)))
        rule.setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { DeskScreen(state, desk) } } }
        rule.waitForIdle()
        rule.onNodeWithTag("bar-details").performClick()
        rule.waitForIdle()
    }

    @Test
    fun deleteAsksFirstAndCancelKeepsTheCard() {
        open(card("yes_no", null))
        rule.onNodeWithContentDescription("Mais opções").assertIsDisplayed().performClick()
        rule.onNodeWithText("Excluir card").assertIsDisplayed().performClick()
        rule.onNodeWithText("Excluir este card? Ele sai da fila sem resposta.").assertIsDisplayed()
        rule.onNodeWithText("Cancelar").performClick()
        rule.waitForIdle()
        assertEquals(emptyList<String>(), declined)
        rule.onNodeWithTag("details-card").assertIsDisplayed()
    }

    @Test
    fun deleteConfirmedSendsDecline() {
        open(card("yes_no", null))
        rule.onNodeWithTag("card-menu").performClick()
        rule.onNodeWithTag("menu-decline").performClick()
        rule.onNodeWithText("Excluir").performClick()
        rule.waitForIdle()
        assertEquals(0, rule.onAllNodesWithText("Excluir este card? Ele sai da fila sem resposta.").fetchSemanticsNodes().size)
        assertEquals(0, rule.onAllNodesWithTag("details-card").fetchSemanticsNodes().size)
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitUntil(20_000) { declined.isNotEmpty() }
        assertEquals(listOf("dc_1"), declined)
    }

    @Test
    fun noMenuWhenTheClientDoesNotOfferDecline() {
        open(card("yes_no", null), actions = Actions.optional - Actions.DECLINE)
        assertEquals(0, rule.onAllNodesWithTag("card-menu").fetchSemanticsNodes().size)
        // The deletion is never one of the main buttons.
        assertEquals(0, rule.onAllNodesWithText("Excluir card").fetchSemanticsNodes().size)
    }

    @Test
    fun yesNoTakesFreeTextSentAsText() {
        open(card("yes_no", null))
        rule.onNodeWithTag("answer-text").performScrollTo().performTextInput("Só depois dos testes")
        rule.onNodeWithTag("send-text").performScrollTo().performClick()
        rule.waitUntil(20_000) { texts.isNotEmpty() }
        assertEquals(listOf("Só depois dos testes"), texts)
        assertEquals(emptyList<String>(), options)
    }

    @Test
    fun strictChoiceHasNoTextField() {
        open(card("choice", false))
        assertEquals(0, rule.onAllNodesWithTag("answer-text").fetchSemanticsNodes().size)
        rule.onNodeWithTag("option-yes").performScrollTo().assertIsDisplayed()
    }
}
