package deciqueue.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import deciqueue.v1.Actions
import deciqueue.v1.AppConnection
import deciqueue.v1.AppState
import deciqueue.v1.Card
import deciqueue.v1.ConnectionStatus
import deciqueue.v1.Queue
import deciqueue.v1.V1Json
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.Instant

/**
 * The category chips filter the desk at once, on cards shaped exactly like the
 * ones a client sends (contract §4.2, §4.4; the shape OpenPoet sends, with the
 * names changed): eleven open cards, most medium effort due today, two quick
 * ones, one of them due within hours, one starred, two fronts.
 *
 * Before test.8 the chip only asked the client to open the deck; OpenPoet put
 * the deck's first card on the desk and sent the whole queue back unfiltered,
 * and the held card on screen did not change either: nothing was filtered.
 */
@RunWith(AndroidJUnit4::class)
class DeckFilterTest {
    init {
        androidx.test.espresso.IdlingPolicies.setIdlingResourceTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        androidx.test.espresso.IdlingPolicies.setMasterPolicyTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
    }

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val name = org.junit.rules.TestName()

    /** A screenshot of each case, for the report (scripts/ui-matrix.sh pulls them). */
    @org.junit.After fun shot() {
        val i = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val config = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("config") ?: "local"
        val dir = i.targetContext.getExternalFilesDir("ui-shots") ?: return
        androidx.test.uiautomator.UiDevice.getInstance(i).takeScreenshot(java.io.File(dir, "$config-filter-${name.methodName}.png"))
    }

    private var state by mutableStateOf(UiState())
    private val now: Instant = Instant.now()

    private fun cardJson(n: Int, effort: String, front: String, status: String, due: Instant? = null, important: Boolean = false) = """
        {"id":"dc_$n","ref":"D-$n","owner":"sessao-$n","front":"$front",
         "question":"Pergunta $n?","context":"Resumo $n.","kind":"choice",
         "options":[{"id":"1","label":"Sim","recommended":true},{"id":"2","label":"Não"}],
         "urgency":"today","effort":"$effort",${due?.let { "\"due_at\":\"$it\"," } ?: ""}
         "overdue":false,"important":$important,"skipped":false,"status":"$status",
         "can_request_context":true,"answers":[],"version":3}
    """

    /** Server shape: D-1 on the desk, eight medium ones, D-10 quick due in 3 h, D-11 quick due in 3 days, D-5 starred. */
    private val cards: List<Card> = buildList {
        add(cardJson(1, "medium", "OpenPoet", "on_desk"))
        for (n in 2..9) add(cardJson(n, "medium", "OpenPoet", "open", important = n == 5))
        add(cardJson(10, "quick", "Treino", "open", due = now + Duration.ofHours(3)))
        add(cardJson(11, "quick", "Treino", "open", due = now + Duration.ofDays(3)))
    }.map { V1Json.decodeFromString(Card.serializer(), it) }

    private val queueJson = """
        {"order":[${cards.joinToString(",") { "\"${it.id}\"" }}],"on_desk":"dc_1",
         "decks":[{"id":"all","label":"All","count":11,"flow":true},{"id":"urgent","label":"Urgent","count":1,"flow":true},
                  {"id":"quick","label":"Quick","count":2,"flow":true},{"id":"important","label":"Important","count":1,"flow":true},
                  {"id":"waiting","label":"Waiting","count":0,"flow":false},{"id":"skipped","label":"Skipped","count":0,"flow":false},
                  {"id":"front:OpenPoet","label":"OpenPoet","count":9,"flow":true},{"id":"front:Treino","label":"Treino","count":2,"flow":true}],
         "counts":{"open":11,"queued":10,"quick":2,"now":0,"on_desk":1}}
    """

    private fun connection(queue: Queue) = AppConnection(
        id = "a", relay = "https://relay.example.com", mailbox = "m-a", key = "", appToken = "t",
        status = ConnectionStatus.ACTIVE, clientName = "Cliente",
        actions = listOf(Actions.SKIP, Actions.SNOOZE, Actions.MARK, Actions.OPEN, Actions.REQUEST_CONTEXT),
        cards = cards.associateBy { it.id }, queue = queue,
    )

    /** Picking a card from the list shows it; clearing the pick goes back to the desk. */
    private val desk = object : DeskActions by DeckFilterNoop {
        override fun pick(c: DeskCard?) { state = state.copy(picked = c?.key) }
    }

    @Before fun setUp() {
        state = UiState(app = AppState(connections = listOf(connection(V1Json.decodeFromString(Queue.serializer(), queueJson)))))
        rule.setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { DeskScreen(state, desk) } } }
        question("Pergunta 1?")
        count("11 na fila")
    }

    private fun question(text: String) = rule.onNodeWithTag("question", useUnmergedTree = true).assertTextEquals(text)
    private fun count(text: String) = rule.onNodeWithTag("queue-count").assertTextEquals(text)
    private fun chip(id: String) = rule.onNodeWithTag("deck-$id").performScrollTo()
    private fun tap(id: String) { chip(id).performClick(); rule.waitForIdle() }

    @Test fun quickShowsOnlyTheQuickCardsAtOnce() {
        tap("quick")
        chip("quick").assertIsSelected()
        chip("all").assertIsNotSelected()
        question("Pergunta 10?")
        count("2 de 11 na fila")
        rule.onAllNodesWithTag("queue-news").assertCountEquals(0)
    }

    @Test fun eachStandardCategoryFiltersOnTheCardFields() {
        tap("urgent"); count("1 de 11 na fila"); question("Pergunta 10?")
        tap("urgent") // off again
        tap("important"); count("1 de 11 na fila"); question("Pergunta 5?")
        tap("all"); count("11 na fila"); chip("important").assertIsNotSelected()
    }

    @Test fun categoriesCombineAndAClientDeckFiltersByFront() {
        tap("quick"); tap("urgent")
        count("1 de 11 na fila"); question("Pergunta 10?")
        tap("urgent"); tap("quick")
        tap("front:Treino"); count("2 de 11 na fila"); question("Pergunta 10?")
        tap("important")
        count("0 de 11 na fila")
        rule.onNodeWithTag("empty-filter").assertIsDisplayed()
        tap("all"); count("11 na fila")
    }

    @Test fun aCategoryWinsOverACardPickedFromTheList() {
        state = state.copy(picked = "a/dc_3")
        rule.waitForIdle()
        question("Pergunta 3?")
        tap("quick")
        question("Pergunta 10?")
        count("2 de 11 na fila")
    }

    @Test fun insideAFilterTheCardOnScreenStillHolds() {
        tap("quick")
        question("Pergunta 10?")
        // A sync brings D-11 to the front of the client's order: the cover stays, a hint shows.
        val q = state.connections.single().queue!!
        state = UiState(app = AppState(connections = listOf(connection(q.copy(order = listOf("dc_11") + (q.order - "dc_11"), onDesk = "dc_11")))))
        rule.waitForIdle()
        question("Pergunta 10?")
        rule.onNodeWithTag("queue-news").assertIsDisplayed()
        assertEquals(2, state.all.count { it.card.effort == "quick" })
    }
}

private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.assertCountEquals(n: Int) =
    assertEquals(n, fetchSemanticsNodes().size)

/** Does nothing: the test only watches what the screen shows. */
private object DeckFilterNoop : DeskActions {
    override fun pick(c: DeskCard?) {}
    override fun presented(c: DeskCard) {}
    override fun answerOption(c: DeskCard, optionId: String) {}
    override fun answerText(c: DeskCard, text: String, fromAudio: Boolean) {}
    override fun skip(c: DeskCard) {}
    override fun snooze(c: DeskCard, minutes: Int) {}
    override fun mark(c: DeskCard) {}
    override fun openLink(c: DeskCard) {}
    override fun requestContext(c: DeskCard, text: String, fromAudio: Boolean) {}
    override fun transcribe(c: DeskCard, audio: ByteArray, contentType: String, done: (Result<String>) -> Unit) = done(Result.failure(Exception()))
}
