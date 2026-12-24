package deciqueue.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Configurações: the gear in the top bar opens it; the notification checks
 * live there (state and shortcut of each missing item), with the connections,
 * the relay and the microphone. The desk has no notification warning, only a
 * dot on the gear while something is missing. The top bar fits a narrow
 * screen with a large font.
 */
@RunWith(AndroidJUnit4::class)
class SettingsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val name = org.junit.rules.TestName()

    /** A screenshot of each case, for the report (scripts/ui-matrix.sh pulls them). */
    @org.junit.After fun shot() {
        val i = InstrumentationRegistry.getInstrumentation()
        val config = InstrumentationRegistry.getArguments().getString("config") ?: "local"
        val dir = i.targetContext.getExternalFilesDir("ui-shots") ?: return
        androidx.test.uiautomator.UiDevice.getInstance(i).takeScreenshot(java.io.File(dir, "$config-settings-${name.methodName}.png"))
    }

    init {
        androidx.test.espresso.IdlingPolicies.setIdlingResourceTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        androidx.test.espresso.IdlingPolicies.setMasterPolicyTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
    }

    private val fixed = mutableListOf<NotifyHealth.Fix>()

    private val actions = object : AppActions {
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
        override fun transcribe(c: DeskCard, audio: ByteArray, contentType: String, done: (Result<String>) -> Unit) {}
        override fun transcribeOn(connectionId: String, audio: ByteArray, contentType: String, done: (Result<String>) -> Unit) {}
    }

    private val cards = listOf("1", "2").map { Card(id = it, ref = "D-$it", question = "Pergunta $it?", context = "Resumo $it.", kind = Kinds.CHOICE, status = States.OPEN, urgency = "today", version = 1) }
    private val state = UiState(app = AppState(connections = listOf(AppConnection(
        id = "a", relay = "https://relay.example.com", mailbox = "m", key = "", appToken = "t",
        status = ConnectionStatus.ACTIVE, clientName = "Cliente de teste", actions = listOf(Actions.SKIP, Actions.SNOOZE),
        cards = cards.associateBy { it.id }, queue = Queue(order = cards.map { it.id }, onDesk = "1"),
    ))), relay = "https://relay.example.com")

    private val missing = listOf(
        NotifyHealth.Check("notifications", "Permissão de notificação", true, "O app pode notificar."),
        NotifyHealth.Check("battery", "Bateria sem restrição", false, "Com economia de bateria, o Android adia a verificação.", NotifyHealth.Fix.BATTERY, "Liberar"),
        NotifyHealth.Check("background", "Última verificação com o app fechado", false, "Ainda não aconteceu nenhuma."),
    )
    private val allOk = missing.map { it.copy(ok = true, fix = null) }

    private var health by mutableStateOf(missing)

    private fun show(width: Int? = null, fontScale: Float? = null) = rule.setContent {
        val base = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale ?: base.fontScale)) {
            MaterialTheme {
                Surface(if (width != null) Modifier.width(width.dp).fillMaxHeight() else Modifier) {
                    AppScreen(state, actions, health, onFix = { fixed += it })
                }
            }
        }
    }

    @Test fun theDeskHasNoNotificationWarningOnlyADotOnTheGear() {
        show()
        rule.onNodeWithTag("desk-card").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithText("podem não chegar", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(0, rule.onAllNodesWithTag("notify-warning", useUnmergedTree = true).fetchSemanticsNodes().size)
        rule.onNodeWithTag("settings-dot", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun noDotWhenNothingIsMissing() {
        health = allOk
        show()
        rule.onNodeWithTag("desk-card").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithTag("settings-dot", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test fun theGearOpensSettingsWithEachMissingItemAndItsShortcut() {
        show()
        rule.onNodeWithTag("settings").performClick()
        rule.onNodeWithTag("settings-screen").assertIsDisplayed()
        rule.onNodeWithTag("notify-summary", useUnmergedTree = true).assertTextContains("falta 2 itens", substring = true)
        rule.onNodeWithTag("check-battery", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("fix-battery").performScrollTo().performClick()
        assertEquals(listOf(NotifyHealth.Fix.BATTERY), fixed)
        // What else is configuration: connections and the relay, the microphone, the version.
        rule.onNodeWithTag("connection-a", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("relay").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("new-connection").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("section-microphone", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("mic-state", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("section-about", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        // The desk is a tap away, and it still has no warning.
        rule.onNodeWithTag("settings").performClick()
        rule.onNodeWithTag("desk-card").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithText("podem não chegar", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test fun withoutConnectionsTheAppOpensOnSettings() {
        rule.setContent {
            MaterialTheme { Surface { AppScreen(UiState(), actions, health, onFix = {}) } }
        }
        rule.onNodeWithTag("settings-screen").assertIsDisplayed()
        rule.onNodeWithTag("relay").performScrollTo().assertIsDisplayed()
    }

    @Test fun theTopBarFitsANarrowScreenWithALargeFont() {
        show(width = 320, fontScale = 1.3f)
        val bar = rule.onNodeWithTag("top-bar").fetchSemanticsNode().boundsInRoot
        val title = rule.onNodeWithTag("app-title", useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        title.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        assertTrue("the title has a text layout", layouts.isNotEmpty())
        assertFalse("the title is cut", layouts[0].hasVisualOverflow)
        assertEquals(1, layouts[0].lineCount)
        val list = rule.onNodeWithTag("list").fetchSemanticsNode().boundsInRoot
        val gear = rule.onNodeWithTag("settings").fetchSemanticsNode().boundsInRoot
        for ((name, b) in listOf("list" to list, "settings" to gear)) {
            assertTrue("$name leaves the bar: $b outside $bar", b.left >= bar.left - 1 && b.right <= bar.right + 1)
            assertTrue("$name covers the title: $b over ${title.boundsInRoot}", b.left >= title.boundsInRoot.right - 1)
        }
        // Whole: the icon button keeps its 40 dp (Material adds the 48 dp touch area around it).
        val dp = rule.density.density
        assertTrue("the gear is cut: ${gear.width / dp} x ${gear.height / dp} dp", gear.width >= 40f * dp - 1 && gear.height >= 40f * dp - 1)
    }
}
