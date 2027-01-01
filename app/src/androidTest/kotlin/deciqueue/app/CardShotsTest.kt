package deciqueue.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import deciqueue.v1.Card
import deciqueue.v1.V1Json
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Screenshots of cards given from outside, to compare two versions of the app
 * or of a client: every `cards/<name>.json` (one contract card) in the app's
 * external files directory is drawn on the cover, opened, and scrolled to the
 * end. Without the directory it does nothing. The images go to `ui-shots`.
 */
@RunWith(AndroidJUnit4::class)
class CardShotsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun cards() {
        val files = File(instrumentation.targetContext.getExternalFilesDir(null), "cards").listFiles { f -> f.extension == "json" }.orEmpty().sortedBy { it.name }
        val first = files.firstOrNull() ?: return
        val dark = InstrumentationRegistry.getArguments().getString("dark") == "true"
        val label = InstrumentationRegistry.getArguments().getString("config") ?: "local"
        val out = instrumentation.targetContext.getExternalFilesDir("ui-shots") ?: error("no directory for the images")
        val device = UiDevice.getInstance(instrumentation)
        val cards = files.associateWith { V1Json.decodeFromString(Card.serializer(), it.readText()) }
        var shown by mutableStateOf(first)
        rule.setContent {
            MaterialTheme(if (dark) dynamicDarkColorScheme(rule.activity) else dynamicLightColorScheme(rule.activity)) {
                Surface(Modifier.fillMaxSize()) { Box(Modifier.safeDrawingPadding()) {
                    key(shown) { DeskScreen(FormattingCards.state(cards.getValue(shown)), OriginNoop) }
                } }
            }
        }
        fun shoot(step: String) {
            rule.waitForIdle()
            device.waitForIdle()
            Thread.sleep(1_000) // the card is still coming in after the first idle
            val image = File(out, "$label-${shown.nameWithoutExtension}-$step.png")
            assertTrue("no image: $image", device.takeScreenshot(image))
        }
        for (f in files) {
            rule.runOnUiThread { shown = f }
            shoot("1-capa")
            rule.onNodeWithTag("bar-details").performClick()
            shoot("2-aberto")
            rule.onNodeWithTag("close-details").performScrollTo()
            rule.waitForIdle()
            rule.onNodeWithTag("close-details").performScrollTo().assertIsDisplayed()
            shoot("3-fim")
        }
    }
}
