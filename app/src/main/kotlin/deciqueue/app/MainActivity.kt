package deciqueue.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
        // Edge to edge (Android 15 forces it anyway), with the system bars'
        // icons dark on the light theme and light on the dark one: they
        // were white on the light app, hardly visible. The 3-button bar gets
        // the system's contrast scrim; the content keeps clear of both bars
        // (safeDrawingPadding in AppScreen).
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(SystemBars.LIGHT_SCRIM, SystemBars.DARK_SCRIM),
        )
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

internal enum class Screen { DESK, LIST, SETTINGS }

/** The 3-button navigation bar's scrims (the same as androidx.activity's defaults). */
internal object SystemBars {
    val LIGHT_SCRIM = android.graphics.Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
    val DARK_SCRIM = android.graphics.Color.argb(0x80, 0x1b, 0x1b, 0x1b)
}

/** What the screens outside the desk ask of the app: the view model in the app, a recorder in the UI tests. */
interface AppActions : DeskActions {
    fun dismiss(opId: String)
    fun accept(id: String)
    fun remove(id: String, done: String)
    fun showLink(id: String)
    fun closeLink()
    fun newConnection(relay: String)
    fun retryPush()
    /** The same transcription as [transcribe], for a field that belongs to no card. */
    fun transcribeOn(connectionId: String, audio: ByteArray, contentType: String, done: (Result<String>) -> Unit)
}

@Composable
fun App(vm: AppViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = context as? android.app.Activity
    // A one-time URL from open_link opens in the browser at once; errors wait for an OK.
    LaunchedEffect(state.app.notices) {
        state.app.notices.filter { it.ok && it.url != null }.forEach { n ->
            Browser.open(context, n.url)
            vm.dismiss(n.opId)
        }
    }
    val health = rememberNotifyHealth(state, vm)
    AppScreen(state, vm, health, onFix = { fix -> if (activity != null) NotifyHealth.fix(activity, fix) { vm.retryPush() } })
}

/**
 * The whole app below the theme: the top bar (title, Lista or Mesa, the gear of
 * Configurações), the status line, and the screen in use. Settings hold what is
 * configuration (connections, the relay, notifications, the microphone); the desk
 * shows cards only, with at most a dot on the gear while a notification check fails.
 */
@Composable
fun AppScreen(
    state: UiState,
    actions: AppActions,
    health: List<NotifyHealth.Check>,
    onFix: (NotifyHealth.Fix) -> Unit,
    drafts: MutableMap<String, String> = remember { androidx.compose.runtime.mutableStateMapOf() },
) {
    var screen by rememberSaveable { mutableStateOf(Screen.DESK) }
    // The categories picked on the desk (or from the list), kept across both screens.
    val filter = rememberSaveable { mutableStateOf(emptyList<String>()) }
    // Notifications that may not arrive: a dot on the gear, the details in Settings.
    val pending = state.connections.any { it.status == ConnectionStatus.ACTIVE } && health.any { it.ok == false && it.id != "background" }
    val noConnections = state.connections.isEmpty()
    val shown = if (noConnections && screen != Screen.LIST) Screen.SETTINGS else screen

    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(16.dp)) {
        TopBar(shown, pending, onList = { screen = if (shown == Screen.DESK) Screen.LIST else Screen.DESK },
            onSettings = { screen = if (shown == Screen.SETTINGS) Screen.DESK else Screen.SETTINGS }, canLeaveSettings = !noConnections)
        val outbox = state.app.outbox.size
        val status = listOfNotNull(
            if (state.busy) "…" else null,
            if (outbox > 0) "$outbox na fila de envio" else null,
            state.message,
        ).joinToString(" · ")
        if (status.isNotEmpty()) Text(status, Modifier.testTag("status"), style = MaterialTheme.typography.bodySmall)
        state.app.notices.filterNot { it.ok }.forEach { n ->
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("notice")) {
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(noticeText(n.code, n.message), Modifier.weight(1f))
                    TextButton(onClick = { actions.dismiss(n.opId) }, modifier = Modifier.testTag("notice-ok")) { Text("OK") }
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        state.asking?.let { AcceptDialog(it, actions) }
        val showing = state.showing?.let { id -> state.connections.firstOrNull { it.id == id } }
        when {
            showing != null -> LinkScreen(showing, actions)
            shown == Screen.SETTINGS -> {
                if (!noConnections) BackHandler { screen = Screen.DESK }
                SettingsScreen(state, actions, health, onFix)
            }
            shown == Screen.LIST -> {
                BackHandler { screen = Screen.DESK }
                ListScreen(state, actions, onDeck = { filter.value = listOf(it); actions.pick(null) }) { screen = Screen.DESK }
            }
            else -> DeskScreen(state, actions, drafts, filter)
        }
    }
}

/**
 * Title on the left, then Lista (Mesa when away from the desk) and the gear. The title
 * keeps its size and the actions keep theirs: on a narrow screen with a large font the
 * row still fits (checked by SettingsTest at 360 dp and font 1.3).
 */
@Composable
private fun TopBar(shown: Screen, pending: Boolean, onList: () -> Unit, onSettings: () -> Unit, canLeaveSettings: Boolean) {
    Row(Modifier.fillMaxWidth().testTag("top-bar"), verticalAlignment = Alignment.CenterVertically) {
        Text("DeciQueue", Modifier.weight(1f).testTag("app-title"), style = MaterialTheme.typography.headlineSmall, maxLines = 1)
        if (shown != Screen.SETTINGS || canLeaveSettings) {
            TextButton(onClick = onList, modifier = Modifier.testTag("list")) {
                Text(if (shown == Screen.DESK) "Lista" else "Mesa", maxLines = 1)
            }
        }
        IconButton(onClick = onSettings, modifier = Modifier.testTag("settings")) {
            BadgedBox(badge = { if (pending) Badge(Modifier.testTag("settings-dot")) }) {
                Icon(Icons.Default.Settings, contentDescription = if (pending) "Configurações (há avisos que podem não chegar)" else "Configurações",
                    tint = if (shown == Screen.SETTINGS) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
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
fun AcceptDialog(c: AppConnection, vm: AppActions) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Aceitar conexão?") },
        text = { Text("${c.clientName ?: "Um cliente"} quer se conectar e mandar cards de decisão para este aparelho.") },
        confirmButton = { Button(onClick = { vm.accept(c.id) }, modifier = Modifier.testTag("accept")) { Text("Aceitar") } },
        dismissButton = { TextButton(onClick = { vm.remove(c.id, "Conexão recusada") }, modifier = Modifier.testTag("decline")) { Text("Recusar") } },
    )
}

@Composable
fun LinkScreen(c: AppConnection, vm: AppActions) {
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ListScreen(state: UiState, vm: AppActions, onDeck: (String) -> Unit = {}, onPick: () -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // A category opens the desk filtered by it.
        val picks = deckPicks(state)
        if (picks.isNotEmpty()) {
            val now = java.time.Instant.now()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                picks.forEach { p ->
                    val alone = deciqueue.v1.DeckFilter(setOf(p))
                    val n = state.all.count { alone.matches(it.connection.id, it.card, now) }
                    OutlinedButton(onClick = { onDeck(p.key); onPick() }, modifier = Modifier.testTag("deck-${p.deck.id}")) {
                        Text("${deckLabel(p.deck.id, p.deck.label)} ($n)")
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
            Text(listOfNotNull(c.card.ref, deciqueue.v1.Origins.of(c.card, c.connection.clientName).short, urgencyText(c.card.urgency), statusText(c.card.status)).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall)
            Text(inlineText(c.card.question), style = MaterialTheme.typography.bodyLarge)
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
