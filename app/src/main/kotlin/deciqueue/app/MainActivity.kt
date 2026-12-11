package deciqueue.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import deciqueue.core.Kind

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A recreated activity gets its launch intent again: pair only on a fresh launch.
        if (savedInstanceState == null) handle(intent)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                    App(vm)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "deciqueue" && data.host == "pair") vm.pairOnce(data.toString())
        // Consume it, so the same link is not replayed when the task is brought back.
        setIntent(Intent(intent).setData(null))
    }
}

@Composable
fun App(vm: AppViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val selected = state.cards.firstOrNull { it.key == state.selected }
    var showSources by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("DeciQueue", style = MaterialTheme.typography.headlineSmall)
            Row {
                TextButton(onClick = { vm.refresh() }, modifier = Modifier.testTag("refresh")) { Text("Atualizar") }
                TextButton(onClick = { showSources = !showSources }, modifier = Modifier.testTag("sources")) { Text("Fontes") }
            }
        }
        val status = listOfNotNull(
            if (state.busy) "…" else null,
            if (state.pending > 0) "${state.pending} na fila de envio" else null,
            state.message,
        ).joinToString(" · ")
        if (status.isNotEmpty()) Text(status, Modifier.testTag("status"), style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        when {
            state.sources.isEmpty() || showSources -> SourcesScreen(state, vm)
            selected != null -> CardScreen(selected, vm)
            else -> DeskScreen(state, vm)
        }
    }
}

@Composable
fun SourcesScreen(state: UiState, vm: AppViewModel) {
    var address by remember { mutableStateOf("") }
    var link by remember { mutableStateOf("") }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Text("Fontes pareadas", style = MaterialTheme.typography.titleMedium)
        if (state.sources.isEmpty()) Text("Nenhuma ainda.")
        state.sources.forEach { s ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Column { Text(s.name); Text(s.base, style = MaterialTheme.typography.bodySmall) }
                TextButton(onClick = { vm.forget(s) }) { Text("Remover") }
            }
        }
        Spacer(Modifier.height(16.dp))
        val pairing = state.pairing
        if (pairing != null) {
            Text("Digite este código em ${pairing.sourceName}:", style = MaterialTheme.typography.titleMedium)
            Text(pairing.userCode, Modifier.padding(vertical = 12.dp).testTag("user-code"),
                style = MaterialTheme.typography.displaySmall.copy(fontFamily = FontFamily.Monospace))
            Text("Abra ${pairing.origin.substringAfter("://")} em outro aparelho ou no navegador, entre na tela de parear o DeciQueue e digite o código. Ele vale por 10 minutos. Esta tela termina sozinha quando você digitar.")
            OutlinedButton(onClick = { vm.cancelPairing() }, modifier = Modifier.padding(top = 8.dp).testTag("cancel-pairing")) { Text("Cancelar") }
            return@Column
        }
        Text("Conectar uma fonte", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth().testTag("source-address"),
            label = { Text("Endereço da fonte") }, placeholder = { Text("exemplo.com.br") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false))
        Button(onClick = { vm.connect(address) }, enabled = address.isNotBlank() && !state.busy, modifier = Modifier.testTag("connect")) {
            Text("Conectar")
        }
        Spacer(Modifier.height(24.dp))
        Text("Recebeu um link de pareamento?", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(link, { link = it }, Modifier.fillMaxWidth().testTag("pair-link"), label = { Text("Link de pareamento") })
        OutlinedButton(onClick = { vm.pair(link); link = "" }, enabled = link.isNotBlank() && !state.busy, modifier = Modifier.testTag("pair")) {
            Text("Parear com o link")
        }
    }
}

@Composable
fun DeskScreen(state: UiState, vm: AppViewModel) {
    if (state.cards.isEmpty()) {
        Text("Nada para decidir agora.", Modifier.testTag("empty"))
        return
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(state.cards, key = { it.key }) { c ->
            Card(Modifier.fillMaxWidth().clickable { vm.select(c.key) }.testTag("card-${c.card.ref}")) {
                Column(Modifier.padding(12.dp)) {
                    Text("${c.card.ref} · ${c.source.name} · ${c.card.urgency}", style = MaterialTheme.typography.labelSmall)
                    Text(c.card.question, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable
fun CardScreen(c: SourcedCard, vm: AppViewModel) {
    var text by remember(c.key) { mutableStateOf("") }
    BackHandler { vm.select(null) }
    val card = c.card
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("${card.ref} · ${c.source.name} · ${card.owner?.label ?: ""}", style = MaterialTheme.typography.labelMedium)
        Text(card.question, style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("question"))
        card.context?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        // Options answer by option only; free text answers by text only (the D-33 lesson).
        card.options.forEach { o ->
            Button(onClick = { vm.answer(c, o.id, null) }, modifier = Modifier.fillMaxWidth().testTag("option-${o.id}")) {
                Text(if (o.recommended) "${o.label}  (recomendada)" else o.label)
            }
        }
        if (card.kind != Kind.YES_NO) {
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().testTag("answer-text"),
                label = { Text(if (card.kind == Kind.OPEN) "Resposta" else "Outra resposta (texto livre)") }, minLines = 2)
            Button(onClick = { vm.answer(c, null, text) }, enabled = text.isNotBlank(), modifier = Modifier.testTag("send-text")) {
                Text("Enviar texto")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { vm.skip(c) }, modifier = Modifier.testTag("skip")) { Text("Pular") }
            OutlinedButton(onClick = { vm.snooze(c, 240) }, modifier = Modifier.testTag("snooze")) { Text("Adiar 4h") }
            OutlinedButton(onClick = { vm.requestContext(c, text.ifBlank { "Preciso de mais contexto." }) },
                modifier = Modifier.testTag("ask-context")) { Text("Pedir contexto") }
        }
        TextButton(onClick = { vm.select(null) }) { Text("Voltar") }
    }
}
