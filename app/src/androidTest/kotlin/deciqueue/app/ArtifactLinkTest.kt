package deciqueue.app

import android.app.Instrumentation
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import deciqueue.v1.Actions
import deciqueue.v1.AppConnection
import deciqueue.v1.Card
import deciqueue.v1.CardLink
import deciqueue.v1.ConnectionStatus
import deciqueue.v1.Kinds
import deciqueue.v1.States
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The link of a card opens what the client sent, in the browser: for an
 * OpenPoet artifact that is its full page (/app/artifact/<id>), with the frame,
 * the questions and the comments. The one-time read-only URL (open_link) is
 * only asked for on purpose, from the second button.
 */
@RunWith(AndroidJUnit4::class)
class ArtifactLinkTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    init {
        androidx.test.espresso.IdlingPolicies.setIdlingResourceTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val page = "https://openpoet.example.com/app/artifact/a1b2c3"
    private val asked = mutableListOf<String>()

    /** The browser intents the app sent; none of them starts a browser. */
    private val opened = mutableListOf<Intent>()
    private val browser = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            if (intent.action != Intent.ACTION_VIEW) return null
            opened += intent
            return Instrumentation.ActivityResult(0, null)
        }
    }.also { instrumentation.addMonitor(it) }

    @After fun stop() = instrumentation.removeMonitor(browser)

    private val card = DeskCard(
        AppConnection(
            id = "c1", relay = "https://relay.example.com", mailbox = "m1", key = "", appToken = "t",
            status = ConnectionStatus.ACTIVE, clientName = "OpenPoet", actions = listOf(Actions.OPEN_LINK),
        ),
        Card(
            id = "k1", ref = "D-1", question = "Aprova o plano?", kind = Kinds.YES_NO, status = States.ON_DESK, version = 1,
            link = CardLink(url = page, label = "Artifact", readMinutes = 4, protected = true),
        ),
    )

    private fun open(shown: DeskCard = card) = rule.setContent {
        MaterialTheme { Surface { OpenedCard(shown, DetailsActions(openLink = { asked += it.card.id }), leave = { it() }, onClose = {}) } }
    }

    /** A reading card as an agent asks it (D-393): kind read, an absolute link, not protected. */
    private fun reading(url: String) = card.copy(
        card = Card(
            id = "k393", ref = "D-393", owner = "joao", question = "Plano de melhorias da avaliação geral", kind = Kinds.READ,
            status = States.ON_DESK, version = 1, link = CardLink(url = url, readMinutes = 20),
        ),
    )

    private fun tapOpen() {
        rule.onNodeWithTag("open-link").performScrollTo().performClick()
        rule.waitForIdle()
        instrumentation.waitForIdleSync()
    }

    @Test fun theLinkOpensTheFullArtifactPageInTheBrowser() {
        open()
        rule.onNodeWithTag("open-link").performScrollTo().performClick()
        rule.waitForIdle()
        instrumentation.waitForIdleSync()
        assertEquals("the browser was asked once", 1, opened.size)
        assertEquals(page, opened[0].dataString)
        assertTrue("no one-time link was asked for", asked.isEmpty())
    }

    @Test fun theReadOnlyLinkIsOnlyAskedForOnPurpose() {
        open()
        rule.onNodeWithTag("open-link-once").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("k1"), asked)
        assertTrue(opened.isEmpty())
    }

    @Test fun aReadingCardOpensItsAbsoluteLinkInTheBrowser() {
        val url = "https://openpoet.example.com/app/artifact/2331b3c7"
        open(reading(url))
        rule.onNodeWithText("Abrir: documento (~20 min)").assertExists()
        tapOpen()
        assertEquals("the browser was asked once", 1, opened.size)
        assertEquals(url, opened[0].dataString)
        assertTrue("a browsable intent", opened[0].hasCategory(Intent.CATEGORY_BROWSABLE))
    }

    // D-393 reached the app with an empty url: the tap must not die in silence
    // nor send the browser something it cannot open.
    @Test fun anEmptyLinkIsNotSentToTheBrowser() {
        open(reading(""))
        tapOpen()
        assertTrue("no browser intent", opened.isEmpty())
    }

    @Test fun aBarePathIsNotSentToTheBrowser() {
        open(reading("/app/artifact/2331b3c7"))
        tapOpen()
        assertTrue("no browser intent", opened.isEmpty())
    }
}
