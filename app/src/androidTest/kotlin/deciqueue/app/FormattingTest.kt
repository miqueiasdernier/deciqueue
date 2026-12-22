package deciqueue.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import deciqueue.v1.Card
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The text of a card on screen (contract §4.2.1): spacing, indentation, notes, links and what the screen reader gets. */
@RunWith(AndroidJUnit4::class)
class FormattingTest {
    init {
        androidx.test.espresso.IdlingPolicies.setIdlingResourceTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        androidx.test.espresso.IdlingPolicies.setMasterPolicyTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
    }

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val opened = mutableListOf<String>()
    private val answered = mutableListOf<String>()

    private fun open(card: Card) {
        val desk = DeskCard(FormattingCards.state(card).connections.single(), card)
        rule.setContent {
            MaterialTheme { Surface(Modifier.fillMaxSize()) {
                OpenedCard(desk, DetailsActions(openUrl = { opened += it }, answerOption = { _, o -> answered += o }), leave = { it() }, onClose = {})
            } }
        }
        rule.waitForIdle()
    }

    private fun raw(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true)
    private fun links(tag: String) = raw(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty()
        .sumOf { t -> t.getLinkAnnotations(0, t.length).count { it.item is LinkAnnotation } }

    @Test fun aPlainCardHasSpaceIndentationAndNotes() {
        open(FormattingCards.plain)
        val tags = listOf("context-p0", "context-p1", "context-i2", "context-i3", "context-i4", "context-p5")
        val b = tags.map { raw(it).getBoundsInRoot() }
        b.zipWithNext().forEachIndexed { i, (a, next) -> assertTrue("${tags[i + 1]} is glued: ${next.top - a.bottom}", next.top - a.bottom >= 5.dp) }
        // Every line of an item starts at its text, not at the margin.
        val text = raw("context-i2-text").getBoundsInRoot()
        assertTrue("no indentation", text.left - b[0].left >= 14.dp)
        val note = raw("context-i2-note")
        note.assertTextEquals("→ recomendado: EMBEDDING_PROVIDER=openrouter")
        assertTrue("the note is not below the question", note.getBoundsInRoot().top >= text.bottom && note.getBoundsInRoot().left == text.left)
    }

    @Test fun aTapOnTheCardKeepsItOpenAndOneOutsideClosesIt() {
        var closed = 0
        val short = FormattingCards.plain.copy(context = null, options = emptyList(), authorizes = null, link = null)
        val desk = DeskCard(FormattingCards.state(short).connections.single(), short)
        rule.setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { OpenedCard(desk, DetailsActions(), leave = { it() }, onClose = { closed++ }) } } }
        raw("details-question").performTouchInput { click() }
        rule.waitForIdle()
        assertEquals(0, closed)
        raw("opened-card").performTouchInput { click(androidx.compose.ui.geometry.Offset(width / 2f, 2f)) }
        rule.waitForIdle()
        assertEquals(1, closed)
    }

    @Test fun theOpenedCardSaysItsTitleOnce() {
        open(FormattingCards.plain)
        assertEquals(1, rule.onAllNodes(hasText(FormattingCards.plain.question, substring = true), useUnmergedTree = true).fetchSemanticsNodes().size)
        raw("band-text").assertTextEquals("D-101")
    }

    @Test fun theScreenReaderReadsAnItemAsOneWithoutTheBullet() {
        open(FormattingCards.plain)
        rule.onNodeWithTag("context-i3").assertTextEquals("O estoque é conferido a cada pedido ou uma vez por hora?", "→ recomendado: A cada pedido")
        val heads = rule.onAllNodes(androidx.compose.ui.test.isHeading()).fetchSemanticsNodes().size
        assertTrue("headings: $heads", heads >= 3)
    }

    @Test fun numbersAreReadAndEveryFieldIsFormatted() {
        open(FormattingCards.markdown)
        rule.onNodeWithTag("context-i1").assertTextEquals("1.", "Trocar só SEARCH_URL, sem mexer nos dados já gravados pela loja")
        raw("details-question").assertTextEquals("Trocar o serviço de busca para exemplo-v2?")
        raw("blocks-p0").assertTextEquals("A publicação da versão 2")
        raw("authorizes-p0").assertTextEquals("Mudar SEARCH_URL em produção.")
        raw("context-reply-i1-text").assertTextEquals("não há licença nova")
        raw("consequence-1-i1-text").assertTextEquals("os resultados antigos ficam")
        // What the person typed stays as typed.
        assertEquals(1, rule.onAllNodes(hasText("quanto custa? *só* a troca"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test fun aLinkOpensAndTheWholeOptionStillAnswers() {
        val url = "https://example.com/guia"
        val c = FormattingCards.markdown
        open(c.copy(context = "Veja [o guia]($url) antes.", options = c.options.map { it.copy(consequence = "Veja [o guia]($url).") }))
        rule.onNode(hasAnyAncestor(hasTestTag("context")) and androidx.compose.ui.test.hasClickAction(), useUnmergedTree = true).performScrollTo().performClick()
        assertEquals(listOf(url), opened)
        assertEquals(0, links("consequence-1-p0"))
        rule.onNodeWithTag("option-1").performScrollTo().performClick()
        assertEquals(listOf("1"), answered)
        assertEquals(listOf(url), opened)
    }

    @Test fun hostileTextStaysText() {
        val text = "[a](javascript:alert(1)) [b](intent://x#Intent;end) <a href='https:x'>c</a> <img src=x>"
        open(FormattingCards.markdown.copy(context = text))
        raw("context-p0").assertTextEquals(text)
        assertEquals(0, links("context-p0"))
        assertEquals(0, rule.onAllNodes(hasAnyAncestor(hasTestTag("context")) and androidx.compose.ui.test.hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}
