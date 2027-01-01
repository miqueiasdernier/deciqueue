package deciqueue.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import deciqueue.v1.Card
import deciqueue.v1.Kinds
import deciqueue.v1.CardOption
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

    // Bounds are read unclipped: on a small screen part of the card is below the fold, where the
    // clipped ones are empty (0 dp) and compare to nothing.
    private fun raw(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true)
    private fun links(tag: String) = raw(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty()
        .sumOf { t -> t.getLinkAnnotations(0, t.length).count { it.item is LinkAnnotation } }

    @Test fun aPlainCardHasSpaceIndentationAndNotes() {
        open(FormattingCards.plain)
        val tags = listOf("context-p0", "context-p1", "context-i2", "context-i3", "context-i4", "context-p5")
        val b = tags.map { raw(it).getUnclippedBoundsInRoot() }
        b.zipWithNext().forEachIndexed { i, (a, next) -> assertTrue("${tags[i + 1]} is glued: ${next.top - a.bottom}", next.top - a.bottom >= 5.dp) }
        // Every line of an item starts at its text, not at the margin.
        val text = raw("context-i2-text").getUnclippedBoundsInRoot()
        assertTrue("no indentation", text.left - b[0].left >= 14.dp)
        val note = raw("context-i2-note")
        note.assertTextEquals("→ recomendado: EMBEDDING_PROVIDER=openrouter")
        assertTrue("the note is not below the question", note.getUnclippedBoundsInRoot().top >= text.bottom && note.getUnclippedBoundsInRoot().left == text.left)
    }

    @Test fun aTapOnTheCardKeepsItOpenAndOneOutsideClosesIt() {
        var closed = 0
        val short = FormattingCards.plain.copy(context = null, options = emptyList(), authorizes = null, link = null)
        val desk = DeskCard(FormattingCards.state(short).connections.single(), short)
        rule.setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { OpenedCard(desk, DetailsActions(), leave = { it() }, onClose = { closed++ }) } } }
        raw("details-question").performTouchInput { click() }
        rule.waitForIdle()
        assertEquals(0, closed)
        // The margin above the card, measured from the screen: on a small one the card fills the rest.
        rule.onRoot().performTouchInput { click(androidx.compose.ui.geometry.Offset(width / 2f, 2f)) }
        rule.waitForIdle()
        assertEquals(1, closed)
    }

    @Test fun aCrampedCoverKeepsItsFooterWhole() {
        // The smallest cover the desk makes with font 1.3 (190 dp times 1.3), whatever the device.
        val desk = DeskCard(FormattingCards.state(FormattingCards.plain).connections.single(), FormattingCards.plain)
        rule.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, 1.3f)) {
                MaterialTheme { androidx.compose.foundation.layout.Box(Modifier.size(300.dp, 247.dp).testTag("host")) { CardCover(desk) } }
            }
        }
        rule.waitForIdle()
        val host = raw("host").getUnclippedBoundsInRoot()
        for (tag in listOf("footer-source", "footer-kind")) {
            val b = raw(tag).getUnclippedBoundsInRoot()
            assertTrue("$tag has no room: $b in $host", b.bottom - b.top >= 16.dp && b.right > b.left && b.bottom <= host.bottom)
        }
        val question = raw("question").getUnclippedBoundsInRoot()
        assertTrue("no line of the question fits: $question", question.bottom - question.top >= 30.dp)
        assertTrue("the question runs into the footer", question.bottom <= raw("footer-kind").getUnclippedBoundsInRoot().top)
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
        assertTrue("headings: $heads", heads >= 2)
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

    @Test fun theDecisionComesFirstAndNothingIsSaidTwice() {
        val title = "Qual serviço calcula a busca?"
        val c = FormattingCards.plain.copy(question = "$title (e mais 1 decisão)",
            context = "→ recomendado: Serviço de exemplo\n\nMais 1 decisão:\n- O estoque é conferido a cada pedido? → recomendado: Sim, na hora\n\nComo a busca e o estoque vão funcionar.")
        open(c)
        val top = { tag: String -> raw(tag).getUnclippedBoundsInRoot().top }
        val order = listOf("details-question", "card-meta", "context-p0", "context-p1", "context-i2-text", "context-i2-note", "context-p3", "open-link", "option-1", "origin-block")
        order.zipWithNext().forEach { (a, b) -> assertTrue("$b is above $a", top(b) > top(a)) }
        raw("context-p0").assertTextEquals("→ recomendado: Serviço de exemplo")
        for (once in listOf(title, "Plano da loja de exemplo")) {
            assertEquals(once, 1, rule.onAllNodes(hasText(once, substring = true), useUnmergedTree = true).fetchSemanticsNodes().size)
        }
    }

    @Test fun anEmptyContextDrawsNothing() {
        open(FormattingCards.plain.copy(context = " \n", blocks = "", authorizes = ""))
        for (tag in listOf("context", "blocks", "authorizes")) assertEquals(tag, 0, rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size)
        raw("option-1").assertExists()
    }

    @Test fun yesAndNoSayWhatTheyLeadToAndWhichIsRecommended() {
        val short = listOf(CardOption("1", "Sim"), CardOption("2", "Não", recommended = true))
        open(FormattingCards.plain.copy(kind = Kinds.YES_NO, options = short.map { it.copy(consequence = "Depois de ${it.label}: ação e reação.") }))
        raw("consequence-1-p0").assertTextEquals("Depois de Sim: ação e reação.")
        assertTrue(raw("option-2").getUnclippedBoundsInRoot().top >= raw("option-1").getUnclippedBoundsInRoot().bottom)
        assertEquals(1, rule.onAllNodes(hasText("Recomendada", substring = true), useUnmergedTree = true).fetchSemanticsNodes().size)
        rule.onNodeWithTag("option-2").performScrollTo().performClick()
        assertEquals(listOf("2"), answered)
    }

    @Test fun yesAndNoAreTwoAnswersWhateverTheirIds() {
        open(FormattingCards.plain.copy(kind = Kinds.YES_NO, options = listOf(CardOption("no", "Não"), CardOption("ok", "Sim"))))
        for (id in listOf("no", "ok")) rule.onNodeWithTag("option-$id").assertExists()
        rule.onNodeWithTag("option-ok").performScrollTo().performClick()
        assertEquals(listOf("ok"), answered)
    }

    @Test fun aQuestionNoSizeFitsIsNotShownInPart() {
        val desk = DeskCard(FormattingCards.state(FormattingCards.plain).connections.single(), FormattingCards.plain.copy(question = "WWW ".repeat(50).trim()))
        rule.setContent { MaterialTheme { androidx.compose.foundation.layout.Box(Modifier.size(200.dp, 200.dp)) { CardCover(desk) } } }
        // The short notice is for the largest letters.
        val shown = raw("question").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("") { it.text }
        assertTrue("shown: $shown", shown == "Pergunta longa: abra o card para ler inteira" || shown == "Abrir card")
    }

    @Test fun theCoverShowsTheSentencesThatFit() {
        val first = "Primeira frase, inteira."
        val desk = DeskCard(FormattingCards.state(FormattingCards.plain).connections.single(), FormattingCards.plain.copy(question = "Seguir?", context = "$first Segunda" + " que não cabe".repeat(80) + "."))
        rule.setContent { MaterialTheme { androidx.compose.foundation.layout.Box(Modifier.size(340.dp, 300.dp)) { CardCover(desk) } } }
        raw("cover-summary").assertTextEquals(first)
    }

    @Test fun aCoverWithNothingToSumUpHasNoSummary() {
        val desk = DeskCard(FormattingCards.state(FormattingCards.plain).connections.single(), FormattingCards.plain.copy(question = "Seguir?", context = null))
        rule.setContent { MaterialTheme { androidx.compose.foundation.layout.Box(Modifier.size(340.dp, 300.dp)) { CardCover(desk) } } }
        raw("question").assertExists()
        raw("cover-summary").assertDoesNotExist()
    }

    @Test fun theCoverNeverStopsInTheMiddleOfASentence() {
        val context = "Primeira frase com acentuação e coração. Segunda frase, um pouco maior do que a primeira. Terceira frase que já não cabe na capa, porque ela é pequena e o texto é grande. Quarta."
        val question = "Uma pergunta comprida, com quase duzentos caracteres, que ainda assim precisa aparecer inteira na capa do card, porque é a primeira coisa que a pessoa lê quando abre o aplicativo no celular?"
        val desk = DeskCard(FormattingCards.state(FormattingCards.plain).connections.single(), FormattingCards.plain.copy(question = question, context = context))
        rule.setContent { MaterialTheme { androidx.compose.foundation.layout.Box(Modifier.size(340.dp, 300.dp)) { CardCover(desk) } } }
        rule.waitForIdle()
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        rule.onNodeWithTag("question", useUnmergedTree = true).assertExists()
        for (tag in listOf("question", "cover-summary")) {
            // With very large letters there is no summary, and the notice takes the place of the question.
            rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.config?.get(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        }
        assertTrue("the cover cuts a text", layouts.none { it.hasVisualOverflow })
        val shown = layouts.getOrNull(1)?.layoutInput?.text?.text.orEmpty()
        assertTrue("shown: $shown", shown.isEmpty() || (context.startsWith(shown) && shown.endsWith(".")))
    }

    @Test fun hostileTextStaysText() {
        val text = "[a](javascript:alert(1)) [b](intent://x#Intent;end) <a href='https:x'>c</a> <img src=x>"
        open(FormattingCards.markdown.copy(context = text))
        raw("context-p0").assertTextEquals(text)
        assertEquals(0, links("context-p0"))
        assertEquals(0, rule.onAllNodes(hasAnyAncestor(hasTestTag("context")) and androidx.compose.ui.test.hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}
