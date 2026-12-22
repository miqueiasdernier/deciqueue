package deciqueue.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import deciqueue.v1.Actions
import deciqueue.v1.AppConnection
import deciqueue.v1.AppState
import deciqueue.v1.Card
import deciqueue.v1.CardLink
import deciqueue.v1.CardOption
import deciqueue.v1.CardOrigin
import deciqueue.v1.ConnectionStatus
import deciqueue.v1.ContextRequest
import deciqueue.v1.Kinds
import deciqueue.v1.Queue
import deciqueue.v1.States
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Invented cards for the formatting tests: one in plain text, as clients send today, and one in markdown. */
internal object FormattingCards {
    private const val TITLE = "«Plano da loja de exemplo»: 3 decisões esperando você"

    val plain = Card(
        id = "p", ref = "D-101", front = "Loja de exemplo", question = TITLE, kind = Kinds.CHOICE,
        context = "Artifact «Plano da loja de exemplo»: como a busca, o estoque e os avisos vão funcionar na primeira versão da loja.\n" +
            "Decisões pendentes:\n" +
            "• Qual serviço calcula a busca por semelhança na primeira versão da loja? → recomendado: EMBEDDING_PROVIDER=openrouter\n" +
            "• O estoque é conferido a cada pedido ou uma vez por hora? → recomendado: A cada pedido\n" +
            "• Que texto vai no aviso de pedido enviado? (resposta em texto)\n" +
            "Abra o Artifact para ver as opções e os prós e contras de cada uma.",
        options = listOf(
            CardOption("1", "Vou responder no Artifact", "Nada é decidido agora. O card sai da fila."),
            CardOption("2", "Seguir com as recomendações", "Grava a opção recomendada de cada pergunta.", recommended = true),
        ),
        link = CardLink("https://example.com/plano", "Plano da loja", 5),
        authorizes = "Registrar as respostas no Artifact e seguir o plano.",
        origin = CardOrigin(kind = "session", project = "Loja de exemplo", session = "Sessão de exemplo", artifact = "Plano da loja de exemplo"),
        urgency = "today", status = States.ON_DESK, version = 1,
    )

    val markdown = Card(
        id = "m", ref = "D-102", front = "Loja de exemplo", question = "Trocar o serviço de busca para `exemplo-v2`?", kind = Kinds.CHOICE,
        context = "A busca atual **sai do ar em janeiro**. Há *duas* saídas:\n\n" +
            "1. Trocar só `SEARCH_URL`, sem mexer nos dados já gravados pela loja\n" +
            "2. Refazer o índice inteiro\n" +
            "   - leva cerca de 2 horas\n   - a loja fica no ar\n\n" +
            "Detalhes em [guia da troca](https://example.com/guia). <b>HTML</b> e ![imagem](https://example.com/a.png) ficam como texto.",
        options = listOf(
            CardOption("1", "Trocar só a `SEARCH_URL`", "**Rápido**, mas:\n- os resultados antigos ficam\n- dá para voltar", recommended = true),
            CardOption("2", "Refazer o índice", "Mais lento e *definitivo*."),
        ),
        blocks = "A publicação da **versão 2**", authorizes = "Mudar `SEARCH_URL` em produção.",
        contextRequest = ContextRequest(text = "quanto custa? *só* a troca", state = "answered", reply = "Custa **zero**:\n- não há licença nova\n- a troca leva 5 minutos"),
        origin = CardOrigin(kind = "agent", agent = "Ana", project = "Loja de exemplo"),
        urgency = "week", status = States.OPEN, version = 1,
    )

    fun state(vararg cards: Card) = UiState(app = AppState(connections = listOf(AppConnection(
        id = "a", relay = "https://relay.example.com", mailbox = "m-a", key = "", appToken = "t",
        status = ConnectionStatus.ACTIVE, clientName = "Cliente",
        actions = listOf(Actions.SKIP, Actions.SNOOZE, Actions.MARK, Actions.REQUEST_CONTEXT),
        cards = cards.associateBy { it.id }, queue = Queue(order = cards.map { it.id }, onDesk = cards.first().id),
    ))))
}

/** Screenshots of the same two cards, light and dark, and with a large font; nothing is asserted here. */
@RunWith(AndroidJUnit4::class)
class FormattingShotsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun shoot(label: String, card: Card, dark: Boolean, open: Boolean = true, list: Boolean = false, font: Float = 1f) {
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, font)) {
                MaterialTheme(if (dark) dynamicDarkColorScheme(rule.activity) else dynamicLightColorScheme(rule.activity)) {
                    Surface(Modifier.fillMaxSize()) {
                        androidx.compose.foundation.layout.Box(Modifier.safeDrawingPadding()) {
                            val other = if (card.id == "p") FormattingCards.markdown else FormattingCards.plain
                            val state = FormattingCards.state(card, other)
                            if (list) ListScreen(state, OriginNoop) {} else DeskScreen(state, OriginNoop)
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        if (open) { rule.onNodeWithTag("bar-details").performClick(); rule.waitForIdle() }
        val dir = instrumentation.targetContext.getExternalFilesDir("ui-shots") ?: return
        val device = UiDevice.getInstance(instrumentation)
        device.waitForIdle()
        Thread.sleep(700) // the window's own fade-in
        val config = InstrumentationRegistry.getArguments().getString("config") ?: "local"
        device.takeScreenshot(File(dir, "$config-format-$label-${if (dark) "dark" else "light"}.png"))
    }

    @Test fun plainLight() = shoot("plain", FormattingCards.plain, dark = false)
    @Test fun plainDark() = shoot("plain", FormattingCards.plain, dark = true)
    @Test fun markdownLight() = shoot("markdown", FormattingCards.markdown, dark = false)
    @Test fun markdownDark() = shoot("markdown", FormattingCards.markdown, dark = true)
    @Test fun coverLight() = shoot("cover", FormattingCards.plain, dark = false, open = false)
    @Test fun coverDark() = shoot("cover", FormattingCards.plain, dark = true, open = false)
    @Test fun listLight() = shoot("list", FormattingCards.markdown, dark = false, open = false, list = true)
    @Test fun largeFontLight() = shoot("font200", FormattingCards.plain, dark = false, font = 2f)
}
