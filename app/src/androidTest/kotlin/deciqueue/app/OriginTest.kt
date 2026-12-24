package deciqueue.app

import android.app.Instrumentation
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.printToString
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith

/**
 * Every card says who asks, on cards shaped like the ones OpenPoet sends
 * (contract §4.2 origin): an agent of cliente, an agent working on an OpenPoet
 * session, a session's artifact question, and an old card without `origin`
 * whose owner is a session id. The cover, the bands behind it, the opened
 * card, the list and nothing anywhere shows an id.
 */
@RunWith(AndroidJUnit4::class)
class OriginTest {
    init {
        androidx.test.espresso.IdlingPolicies.setIdlingResourceTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        androidx.test.espresso.IdlingPolicies.setMasterPolicyTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
    }

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val name = TestName()

    /** A screenshot of each case, for the report (scripts/ui-matrix.sh pulls them). */
    @After fun shot() {
        instrumentation.removeMonitor(browser)
        val config = InstrumentationRegistry.getArguments().getString("config") ?: "local"
        val dir = instrumentation.targetContext.getExternalFilesDir("ui-shots") ?: return
        androidx.test.uiautomator.UiDevice.getInstance(instrumentation).takeScreenshot(java.io.File(dir, "$config-origin-${name.methodName}.png"))
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val opened = mutableListOf<Intent>()
    private val browser = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            if (intent.action != Intent.ACTION_VIEW) return null
            opened += intent
            return Instrumentation.ActivityResult(0, null)
        }
    }.also { instrumentation.addMonitor(it) }

    private var state by mutableStateOf(UiState())
    private val sessionId = "ec7a2ff9-fd7d-4681-a47c-fe35c3bbebaf"

    private fun card(n: Int, owner: String?, origin: String?) = V1Json.decodeFromString(Card.serializer(), """
        {"id":"dc_$n","ref":"D-$n",${owner?.let { "\"owner\":\"$it\"," } ?: ""}"front":"Assunto $n",
         "question":"Pergunta $n?","context":"Resumo $n.","kind":"yes_no",
         "options":[{"id":"yes","label":"Sim"},{"id":"no","label":"Não"}],
         "urgency":"today","effort":"quick","overdue":false,"important":false,"skipped":false,"status":"open",
         "can_request_context":true,"answers":[],${origin?.let { "\"origin\":$it," } ?: ""}"version":2}
    """)

    private val maura = card(1, "Bia", """{"kind":"agent","agent":"Bia"}""")
    private val iara = card(2, "Ana", """{"kind":"agent","agent":"Ana","project":"Loja","task":"Login DEV com Google próprio",
        "url":"https://openpoet.example.com/app/session/$sessionId"}""")
    private val artifact = card(3, "Site", """{"kind":"session","project":"Site","session":"Sessão de 12/12, 15:36",
        "artifact":"Plano de publicação","url":"https://openpoet.example.com/app/session/$sessionId"}""")
    private val old = card(4, sessionId, null)

    private fun show(vararg cards: Card, list: Boolean = false) {
        val conn = AppConnection(
            id = "a", relay = "https://relay.example.com", mailbox = "m-a", key = "", appToken = "t",
            status = ConnectionStatus.ACTIVE, clientName = "OpenPoet",
            actions = listOf(Actions.SKIP, Actions.SNOOZE, Actions.MARK, Actions.OPEN),
            cards = cards.associateBy { it.id }, queue = Queue(order = cards.map { it.id }, onDesk = cards.first().id),
        )
        state = UiState(app = AppState(connections = listOf(conn)))
        rule.setContent {
            MaterialTheme { Surface(Modifier.fillMaxSize()) {
                if (list) ListScreen(state, OriginNoop) {} else DeskScreen(state, OriginNoop)
            } }
        }
        rule.waitForIdle()
    }

    /** No text anywhere on screen holds the session id or a piece of it. */
    private fun noIdOnScreen() {
        val tree = rule.onRoot(useUnmergedTree = true).printToString(maxDepth = Int.MAX_VALUE)
        assertFalse("an id is on screen:\n$tree", tree.contains("ec7a2ff9"))
    }

    /** The origin lines fit the card: one line each, not wider than the cover. */
    private fun fits(tag: String) {
        val cover = rule.onNodeWithTag("card-cover", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val node = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        val b: Rect = node.boundsInRoot
        assertTrue("$tag outside the cover: $b in $cover", b.left >= cover.left - 1 && b.right <= cover.right + 1)
        val layout = node.config.getOrNull(SemanticsProperties.Text)
        assertTrue("$tag has no text", !layout.isNullOrEmpty())
    }

    @Test fun anAgentSaysItAsks() {
        show(maura, iara)
        rule.onNodeWithTag("origin", useUnmergedTree = true).assertTextEquals("Bia pergunta")
        assertEquals(0, rule.onAllNodesWithTag("origin-detail", useUnmergedTree = true).fetchSemanticsNodes().size)
        fits("origin")
        // The band behind names Ana, not a number; the whole card's own band has its reference.
        val bands = rule.onAllNodesWithTag("band-text", useUnmergedTree = true).fetchSemanticsNodes()
            .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString() }
        assertTrue("bands = $bands", "D-1" in bands && "Ana · Pergunta 2?" in bands)
        noIdOnScreen()
    }

    @Test fun anAgentOnASessionShowsTheProjectAndTheTaskAndOpensTheSession() {
        show(iara)
        rule.onNodeWithTag("origin", useUnmergedTree = true).assertTextEquals("Ana pergunta")
        rule.onNodeWithTag("origin-detail", useUnmergedTree = true).assertTextEquals("Loja · Task: Login DEV com Google próprio")
        fits("origin"); fits("origin-detail")
        rule.onNodeWithTag("bar-details").performClick()
        rule.onNodeWithTag("origin-block", useUnmergedTree = true).performScrollTo()
        // The cover and the opened card both say it.
        assertTrue(rule.onAllNodesWithText("Ana pergunta", useUnmergedTree = true).fetchSemanticsNodes().size >= 2)
        rule.onNodeWithTag("open-origin").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("https://openpoet.example.com/app/session/$sessionId"), opened.map { it.dataString })
        noIdOnScreen()
    }

    @Test fun aSessionQuestionShowsTheProjectTheSessionAndTheArtifact() {
        show(artifact)
        rule.onNodeWithTag("origin", useUnmergedTree = true).assertTextEquals("Site")
        rule.onNodeWithTag("origin-detail", useUnmergedTree = true).assertTextEquals("Sessão de 12/12, 15:36 · Artifact «Plano de publicação»")
        fits("origin"); fits("origin-detail")
        noIdOnScreen()
    }

    @Test fun anOldCardFallsBackAndNeverShowsTheSessionId() {
        show(old)
        rule.onNodeWithTag("origin", useUnmergedTree = true).assertTextEquals("De: Assunto 4")
        rule.onNodeWithTag("bar-details").performClick()
        rule.onNodeWithTag("origin-block", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithTag("open-origin").fetchSemanticsNodes().size)
        noIdOnScreen()
    }

    @Test fun theListNamesWhoAsks() {
        show(maura, iara, artifact, old, list = true)
        rule.onNodeWithTag("row-D-1").assertTextContains("D-1 · Bia", substring = true)
        rule.onNodeWithTag("row-D-2").assertTextContains("D-2 · Ana", substring = true)
        rule.onNodeWithTag("row-D-3").performScrollTo().assertTextContains("D-3 · Site", substring = true)
        rule.onNodeWithTag("row-D-4").performScrollTo().assertTextContains("D-4 · Assunto 4", substring = true)
        noIdOnScreen()
    }
}

/** Does nothing: the test only watches what the screen shows. */
internal object OriginNoop : AppActions {
    override fun dismiss(opId: String) {}
    override fun accept(id: String) {}
    override fun remove(id: String, done: String) {}
    override fun showLink(id: String) {}
    override fun closeLink() {}
    override fun newConnection(relay: String) {}
    override fun retryPush() {}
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
    override fun transcribeOn(connectionId: String, audio: ByteArray, contentType: String, done: (Result<String>) -> Unit) = done(Result.failure(Exception()))
}
