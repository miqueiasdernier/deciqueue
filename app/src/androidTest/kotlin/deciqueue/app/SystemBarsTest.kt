package deciqueue.app

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import deciqueue.v1.Actions
import deciqueue.v1.AppConnection
import deciqueue.v1.AppState
import deciqueue.v1.Card
import deciqueue.v1.ConnectionStatus
import deciqueue.v1.Queue
import deciqueue.v1.V1Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith
import java.io.File

/**
 * The system bars on the light app (POCO, test.11): the status bar's and the
 * navigation bar's icons came out white, hardly visible, and the action bar
 * sat against the navigation bar. Their icons follow the theme (dark on
 * light, light on dark), the action bar stays whole above the navigation bar
 * with room to spare, and the card's footer never glues its two texts.
 * scripts/ui-matrix.sh runs this class with gesture and 3-button navigation.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@RunWith(AndroidJUnit4::class)
class SystemBarsTest {
    init {
        androidx.test.espresso.IdlingPolicies.setIdlingResourceTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        androidx.test.espresso.IdlingPolicies.setMasterPolicyTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
    }

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val name = TestName()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val config = InstrumentationRegistry.getArguments().getString("config") ?: "local"

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).close()
    private fun shot(label: String) {
        val dir = instrumentation.targetContext.getExternalFilesDir("ui-shots") ?: return
        device.takeScreenshot(File(dir, "$config-bars-$label.png"))
    }

    @After fun lightAgain() = shell("cmd uimode night no")

    @Test fun theSystemBarIconsFollowTheTheme() {
        // The permission prompt would cover the app; it has nothing to do with the bars.
        shell("pm grant ${instrumentation.targetContext.packageName} android.permission.POST_NOTIFICATIONS")
        for (night in listOf(false, true)) {
            shell("cmd uimode night ${if (night) "yes" else "no"}")
            device.waitForIdle()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                device.waitForIdle()
                scenario.onActivity { activity ->
                    val isNight = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
                    assertEquals("[$config] the app did not switch to night=$night", night, isNight)
                    val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                    assertEquals("[$config] night=$night: status bar icons", !night, bars.isAppearanceLightStatusBars)
                    assertEquals("[$config] night=$night: navigation bar icons", !night, bars.isAppearanceLightNavigationBars)
                    @Suppress("DEPRECATION")
                    assertEquals("[$config] the status bar is see-through (the app's own color behind the icons)", Color.TRANSPARENT, activity.window.statusBarColor)
                }
                shot(if (night) "dark" else "light")
            }
        }
    }

    private fun card(front: String) = V1Json.decodeFromString(Card.serializer(), """
        {"id":"dc_1","ref":"D-1","owner":"Iara","front":"$front",
         "question":"Como entro no WorkOS DEV com a conta de administrador?","context":"Ainda vale. O client A está publicado.",
         "kind":"choice","options":[{"id":"a","label":"A"},{"id":"b","label":"B"}],
         "urgency":"today","effort":"quick","overdue":false,"important":false,"skipped":false,"status":"open",
         "can_request_context":true,"answers":[],"origin":{"kind":"agent","agent":"Iara","project":"EchoIA iOS - mac"},"version":2}
    """)

    private fun showDesk(front: String) {
        // As the app runs on Android 15: edge to edge, insets reported.
        rule.runOnUiThread { WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false) }
        val c = card(front)
        val conn = AppConnection(
            id = "a", relay = "https://relay.example.com", mailbox = "m-a", key = "", appToken = "t",
            status = ConnectionStatus.ACTIVE, clientName = "OpenPoet",
            actions = listOf(Actions.SKIP, Actions.SNOOZE, Actions.MARK, Actions.OPEN),
            cards = mapOf(c.id to c), queue = Queue(order = listOf(c.id), onDesk = c.id),
        )
        val state = UiState(app = AppState(connections = listOf(conn)))
        rule.setContent {
            MaterialTheme { Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) { AppScreen(state, OriginNoop, emptyList(), onFix = {}) } }
        }
        rule.waitForIdle()
        device.waitForIdle()
    }

    @Test fun theActionBarStandsWholeAboveTheNavigationBar() {
        showDesk("EchoIA login DEV")
        val root = rule.activity.window.decorView
        val insets = WindowInsetsCompat.toWindowInsetsCompat(root.rootWindowInsets, root)
            .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val at = IntArray(2).also { root.getLocationOnScreen(it) }
        val safeBottom = at[1] + root.height - insets.bottom
        val bar = device.findObject(androidx.test.uiautomator.By.res("action-bar"))?.visibleBounds
            ?: error("[$config] no action bar on the desk")
        val gap = safeBottom - bar.bottom
        val minGap = (8 * instrumentation.targetContext.resources.displayMetrics.density).toInt()
        assertTrue("[$config] the action bar at $bar reaches into the navigation bar (safe bottom $safeBottom)", gap >= 0)
        assertTrue("[$config] the action bar at $bar is glued to the navigation bar: ${gap}px, want at least ${minGap}px", gap >= minGap)
        for (tag in listOf("bar-snooze", "bar-details", "bar-skip")) {
            val b: Rect = device.findObject(androidx.test.uiautomator.By.res(tag))?.visibleBounds ?: error("[$config] $tag missing")
            assertTrue("[$config] $tag at $b leaves the action bar $bar", bar.contains(b))
        }
        shot("action-bar")
    }

    @Test fun theFooterNeverGluesTheOriginToTheKind() {
        // The text on the POCO's screenshot, long enough to reach the kind.
        showDesk("EchoIA login DEV (Google próprio) com um nome bem comprido que não cabe")
        val source = rule.onNodeWithTag("footer-source", useUnmergedTree = true).getBoundsInRoot()
        val kind = rule.onNodeWithTag("footer-kind", useUnmergedTree = true).getBoundsInRoot()
        assertTrue("[$config] the footer has no room on the cover: $source, $kind", kind.bottom - kind.top >= 12.dp && source.right > source.left)
        val gap = kind.left - source.right
        assertTrue("[$config] origin and kind are glued: gap $gap (origin ends at ${source.right}, kind starts at ${kind.left})", gap >= 8.dp)
        shot("footer")
    }
}
