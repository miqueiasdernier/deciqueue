package deciqueue.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import deciqueue.v1.Actions
import deciqueue.v1.AppConnection
import deciqueue.v1.ConnectionStatus
import deciqueue.v1.Kinds
import deciqueue.v1.States

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val dark = isSystemInDarkTheme()
            // The system's own colors (Android 12+), else the Material defaults.
            val scheme = when {
                Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(this)
                Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(this)
                dark -> darkColorScheme()
                else -> lightColorScheme()
            }
            MaterialTheme(colorScheme = scheme) {
                Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                    App(vm)
                }
            }
        }
        // Notifications (Android 13+) and the wake-up path while closed.
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        Push.start(this)
    }

    override fun onStart() {
        super.onStart()
        vm.onStart()
    }

    override fun onStop() {
        vm.onStop()
        super.onStop()
    }
}

private enum class Screen { DESK, LIST, CONNECTIONS }

@Composable
fun App(vm: AppViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    var screen by remember { mutableStateOf(Screen.DESK) }
    // Text typed into a card, by card: kept across screens and while the queue moves.
    val drafts = remember { androidx.compose.runtime.mutableStateMapOf<String, String>() }
    val context = LocalContext.current

    // A one-time URL from open_link opens in the browser at once; errors wait for an OK.
    LaunchedEffect(state.app.notices) {
        state.app.notices.filter { it.ok && it.url != null }.forEach { n ->
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(n.url))) }
            vm.dismiss(n.opId)
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("DeciQueue", style = MaterialTheme.typography.headlineSmall)
            Row {
                TextButton(onClick = { screen = if (screen == Screen.LIST) Screen.DESK else Screen.LIST }, modifier = Modifier.testTag("list")) {
                    Text(if (screen == Screen.LIST) "Mesa" else "Lista")
                }
                TextButton(onClick = { screen = if (screen == Screen.CONNECTIONS) Screen.DESK else Screen.CONNECTIONS }, modifier = Modifier.testTag("connections")) {
                    Text(if (screen == Screen.CONNECTIONS) "Mesa" else "Conexões")
                }
            }
        }
        val pending = state.app.outbox.size
        val status = listOfNotNull(
            if (state.busy) "…" else null,
            if (pending > 0) "$pending na fila de envio" else null,
            state.message,
        ).joinToString(" · ")
        if (status.isNotEmpty()) Text(status, Modifier.testTag("status"), style = MaterialTheme.typography.bodySmall)
        state.app.notices.filterNot { it.ok }.forEach { n ->
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("notice")) {
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(noticeText(n.code, n.message), Modifier.weight(1f))
                    TextButton(onClick = { vm.dismiss(n.opId) }, modifier = Modifier.testTag("notice-ok")) { Text("OK") }
                }
            }
        }
        // A notification that never comes is invisible: say so on every screen but the one that fixes it.
        val health = rememberNotifyHealth(state, vm)
        if (screen != Screen.CONNECTIONS && state.connections.any { it.status == ConnectionStatus.ACTIVE } &&
            health.any { it.ok == false && it.id != "background" }) {
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { screen = Screen.CONNECTIONS }.testTag("notify-warning")) {
                Text("Os avisos com o app fechado podem não chegar. Toque para ver o que falta.", Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        Spacer(Modifier.height(8.dp))

        state.asking?.let { AcceptDialog(it, vm) }
        val showing = state.showing?.let { id -> state.connections.firstOrNull { it.id == id } }
        when {
            showing != null -> LinkScreen(showing, vm)
            state.connections.isEmpty() || screen == Screen.CONNECTIONS -> ConnectionsScreen(state, vm)
            screen == Screen.LIST -> ListScreen(state, vm) { screen = Screen.DESK }
            else -> DeskScreen(state, vm, drafts)
        }
    }
}

private fun noticeText(code: String?, message: String?): String = when (code) {
    "version_changed" -> "O card mudou enquanto você olhava. Ele voltou para a mesa com a versão nova."
    "already_answered" -> "Esse card já tinha sido respondido."
    "not_actionable" -> "Não dá para fazer isso com esse card agora."
    "invalid_value" -> "Resposta recusada: ${message ?: "valor inválido"}."
    "not_supported" -> "Esse cliente não aceita essa ação."
    "not_found" -> "O card não existe mais."
    else -> message ?: "Algo deu errado."
}

@Composable
fun AcceptDialog(c: AppConnection, vm: AppViewModel) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Aceitar conexão?") },
        text = { Text("${c.clientName ?: "Um cliente"} quer se conectar e mandar cards de decisão para este aparelho.") },
        confirmButton = { Button(onClick = { vm.accept(c.id) }, modifier = Modifier.testTag("accept")) { Text("Aceitar") } },
        dismissButton = { TextButton(onClick = { vm.remove(c.id, "Conexão recusada") }, modifier = Modifier.testTag("decline")) { Text("Recusar") } },
    )
}

@Composable
fun LinkScreen(c: AppConnection, vm: AppViewModel) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val link = c.link?.toString()
    BackHandler { vm.closeLink() }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Nova conexão", style = MaterialTheme.typography.titleLarge)
        when {
            c.status == ConnectionStatus.ACTIVE -> Text("Conectado a ${c.clientName}.", Modifier.testTag("link-connected"))
            link == null -> Text("Este link já foi usado.")
            else -> {
                Text("Cole este link no sistema que vai mandar cards para você (no OpenPoet: Configurações › DeciQueue App). Ele vale uma vez, por 10 minutos, e conecta um único sistema.")
                Text(link, Modifier.testTag("link-text"), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { clipboard.setText(AnnotatedString(link)) }, modifier = Modifier.testTag("copy-link")) { Text("Copiar") }
                    OutlinedButton(onClick = {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
                        context.startActivity(Intent.createChooser(send, "Compartilhar o link"))
                    }, modifier = Modifier.testTag("share-link")) { Text("Compartilhar") }
                }
                Text(if (c.status == ConnectionStatus.ASKING) "Um sistema usou o link." else "Esperando o sistema usar o link…", style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { vm.closeLink() }, modifier = Modifier.testTag("close-link")) { Text("Fechar") }
            if (c.status == ConnectionStatus.WAITING) {
                TextButton(onClick = { vm.remove(c.id, "Link cancelado") }, modifier = Modifier.testTag("cancel-link")) { Text("Cancelar o link") }
            }
        }
    }
}

@Composable
fun ConnectionsScreen(state: UiState, vm: AppViewModel) {
    var relay by remember(state.relay) { mutableStateOf(state.relay) }
    var confirm by remember { mutableStateOf<AppConnection?>(null) }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Conexões", style = MaterialTheme.typography.titleMedium)
        if (state.connections.isEmpty()) Text("Nenhuma ainda. Crie um link e cole no sistema que vai mandar cards para você.")
        state.connections.forEach { c ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("connection-${c.id}"), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text(c.clientName ?: "Link ainda não usado")
                    val what = when (c.status) {
                        ConnectionStatus.WAITING -> "esperando o link ser usado"
                        ConnectionStatus.ASKING -> "esperando você aceitar"
                        ConnectionStatus.ACTIVE -> "${c.ordered.size} cards na fila"
                        else -> "desconectada" + (c.lastError?.let { ": $it" } ?: "")
                    }
                    Text("$what · ${c.relay.substringAfter("://")}", style = MaterialTheme.typography.bodySmall)
                }
                if (c.status == ConnectionStatus.WAITING) TextButton(onClick = { vm.showLink(c.id) }, modifier = Modifier.testTag("show-link-${c.id}")) { Text("Ver link") }
                TextButton(onClick = { confirm = c }, modifier = Modifier.testTag("disconnect-${c.id}")) {
                    Text(if (c.status == ConnectionStatus.ENDED) "Apagar" else "Desconectar")
                }
            }
            HorizontalDivider()
        }
        Spacer(Modifier.height(16.dp))
        NotifyChecks(rememberNotifyHealth(state, vm), vm)
        Spacer(Modifier.height(16.dp))
        Text("Nova conexão", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(relay, { relay = it }, Modifier.fillMaxWidth().testTag("relay"),
            label = { Text("Relé") }, placeholder = { Text("https://relé.exemplo.com") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false))
        Text("O relé só guarda mensagens cifradas; ele não consegue ler os cards.", style = MaterialTheme.typography.bodySmall)
        Button(onClick = { vm.newConnection(relay) }, enabled = relay.isNotBlank() && !state.busy, modifier = Modifier.testTag("new-connection")) {
            Text("Criar link de conexão")
        }
    }
    confirm?.let { c ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Desconectar ${c.clientName ?: "este link"}?") },
            text = { Text("Os cards dele saem do aparelho, e ele deixa de conseguir mandar novos. Para voltar, crie outro link.") },
            confirmButton = { Button(onClick = { vm.remove(c.id, "Desconectado"); confirm = null }, modifier = Modifier.testTag("confirm-disconnect")) { Text("Desconectar") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Voltar") } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ListScreen(state: UiState, vm: AppViewModel, onPick: () -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.connections.filter { it.status == ConnectionStatus.ACTIVE && it.supports(Actions.OPEN) }.forEach { c ->
            val decks = c.queue?.decks.orEmpty().filter { it.flow }
            if (decks.isNotEmpty()) {
                Text(c.clientName ?: "", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    decks.forEach { d ->
                        OutlinedButton(onClick = { vm.openDeck(c, d.id); onPick() }, modifier = Modifier.testTag("deck-${d.id}")) { Text("${deckLabel(d.id, d.label)} (${d.count})") }
                    }
                }
            }
        }
        Text("Na fila", style = MaterialTheme.typography.titleMedium)
        if (state.all.isEmpty()) Text("Nada.")
        state.all.forEach { c -> CardRow(c) { vm.pick(c); onPick() } }
        if (state.aside.isNotEmpty()) {
            Text("Fora da fila", style = MaterialTheme.typography.titleMedium)
            state.aside.forEach { c -> CardRow(c) { vm.pick(c); onPick() } }
        }
    }
}

@Composable
private fun CardRow(c: DeskCard, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick).testTag("row-${c.card.ref}")) {
        Column(Modifier.padding(12.dp)) {
            Text(listOfNotNull(c.card.ref, c.connection.clientName, urgencyText(c.card.urgency), statusText(c.card.status)).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall)
            Text(c.card.question, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** Standard deck ids (contract §4.4) in Portuguese; a client's own deck keeps its label. */
fun deckLabel(id: String, label: String) = when (id) {
    "all" -> "Todos"
    "urgent" -> "Urgentes"
    "quick" -> "Rápidos"
    "important" -> "Com estrela"
    "waiting" -> "Esperando contexto"
    "skipped" -> "Pulados"
    else -> label
}

private fun statusText(s: String) = when (s) {
    States.SNOOZED -> "adiado"
    States.AWAITING_CONTEXT -> "esperando contexto"
    else -> null
}

/** The checklist, read again each time the app comes back (the person may have fixed something in Settings). */
@Composable
fun rememberNotifyHealth(state: UiState, vm: AppViewModel): List<NotifyHealth.Check> {
    var tick by remember { mutableStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return remember(tick, state.app.pushEndpoint, state.app.pushRegistered, state.connections.size) { vm.notifyHealth() }
}

@Composable
fun NotifyChecks(checks: List<NotifyHealth.Check>, vm: AppViewModel) {
    val activity = LocalContext.current as? android.app.Activity
    Column(Modifier.fillMaxWidth().testTag("push-status"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Avisos com o app fechado", style = MaterialTheme.typography.titleMedium)
        checks.forEach { c ->
            Row(Modifier.fillMaxWidth().testTag("check-${c.id}"), verticalAlignment = Alignment.CenterVertically) {
                Text(when (c.ok) { true -> "✓"; false -> "✗"; null -> "•" }, Modifier.padding(end = 10.dp),
                    color = when (c.ok) { true -> Color(0xFF2B9A66); false -> MaterialTheme.colorScheme.error; null -> MaterialTheme.colorScheme.onSurfaceVariant },
                    style = MaterialTheme.typography.titleMedium)
                Column(Modifier.weight(1f)) {
                    Text(c.label, style = MaterialTheme.typography.bodyMedium)
                    Text(c.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (c.fix != null && activity != null) TextButton(onClick = { NotifyHealth.fix(activity, c.fix) { vm.retryPush() } },
                    modifier = Modifier.testTag("fix-${c.id}")) { Text(c.fixLabel ?: "Corrigir") }
            }
        }
    }
}
