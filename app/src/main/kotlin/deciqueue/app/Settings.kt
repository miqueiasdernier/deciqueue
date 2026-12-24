package deciqueue.app

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import deciqueue.v1.AppConnection
import deciqueue.v1.ConnectionStatus
import deciqueue.v1.SpokenText

/**
 * Configurações: everything that is setup rather than deciding. Notifications
 * (each check with its state and the shortcut that fixes it), the connections
 * and the relay a new one is made on, the microphone, and the version.
 */
@Composable
fun SettingsScreen(state: UiState, actions: AppActions, health: List<NotifyHealth.Check>, onFix: (NotifyHealth.Fix) -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("settings-screen"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Configurações", style = MaterialTheme.typography.titleLarge)
        NotificationsSection(health, onFix, active = state.connections.any { it.status == ConnectionStatus.ACTIVE })
        SectionDivider()
        ConnectionsSection(state, actions)
        SectionDivider()
        MicrophoneSection()
        SectionDivider()
        Column(Modifier.testTag("section-about")) {
            SectionTitle("Sobre")
            Text("DeciQueue ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SectionTitle(text: String) = Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 4.dp))

@Composable
private fun SectionDivider() = HorizontalDivider(Modifier.padding(vertical = 8.dp))

/** The checks of NotifyHealth: what is missing first, each with its shortcut. */
@Composable
private fun NotificationsSection(checks: List<NotifyHealth.Check>, onFix: (NotifyHealth.Fix) -> Unit, active: Boolean) {
    val missing = checks.count { it.ok == false }
    Column(Modifier.fillMaxWidth().testTag("section-notifications"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionTitle("Notificações")
        Text(
            when {
                missing == 0 -> "Os avisos com o app fechado estão prontos."
                !active -> "Falta ${plural(missing)} para os avisos chegarem com o app fechado. Vale para quando houver uma conexão."
                else -> "Os avisos com o app fechado podem não chegar: falta ${plural(missing)}."
            },
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("notify-summary"),
        )
        checks.sortedBy { if (it.ok == false) 0 else 1 }.forEach { c ->
            Row(Modifier.fillMaxWidth().testTag("check-${c.id}"), verticalAlignment = Alignment.CenterVertically) {
                Text(when (c.ok) { true -> "✓"; false -> "✗"; null -> "•" }, Modifier.padding(end = 10.dp),
                    color = when (c.ok) { true -> Color(0xFF2B9A66); false -> MaterialTheme.colorScheme.error; null -> MaterialTheme.colorScheme.onSurfaceVariant },
                    style = MaterialTheme.typography.titleMedium)
                Column(Modifier.weight(1f)) {
                    Text(c.label, style = MaterialTheme.typography.bodyMedium)
                    Text(c.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (c.fix != null) TextButton(onClick = { onFix(c.fix) }, modifier = Modifier.testTag("fix-${c.id}")) { Text(c.fixLabel ?: "Corrigir") }
            }
        }
    }
}

private fun plural(n: Int) = if (n == 1) "1 item" else "$n itens"

/** The connections, and the relay a new link is made on. */
@Composable
private fun ConnectionsSection(state: UiState, actions: AppActions) {
    var relay by remember(state.relay) { mutableStateOf(state.relay) }
    var confirm by remember { mutableStateOf<AppConnection?>(null) }
    Column(Modifier.fillMaxWidth().testTag("section-connections"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle("Conexões")
        if (state.connections.isEmpty()) Text("Nenhuma ainda. Crie um link e cole no sistema que vai mandar cards para você.")
        state.connections.forEach { c ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("connection-${c.id}"), verticalAlignment = Alignment.CenterVertically) {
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
                if (c.status == ConnectionStatus.WAITING) TextButton(onClick = { actions.showLink(c.id) }, modifier = Modifier.testTag("show-link-${c.id}")) { Text("Ver link") }
                TextButton(onClick = { confirm = c }, modifier = Modifier.testTag("disconnect-${c.id}")) {
                    Text(if (c.status == ConnectionStatus.ENDED) "Apagar" else "Desconectar")
                }
            }
        }
        Text("Nova conexão", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
        // The relay of a connection is what transcribes: before the first one there is nowhere to send a recording.
        val voice = state.connections.firstOrNull { it.status == ConnectionStatus.ACTIVE }?.id
        TextEntry("relay", "relay", "Relé", relay, { relay = it },
            transcribe = voice?.let { id -> { audio, type, done -> actions.transcribeOn(id, audio, type, done) } },
            onSpoken = { relay = SpokenText.address(it) },
            placeholder = "https://relé.exemplo.com", singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
        ) { idle ->
            Button(onClick = { actions.newConnection(relay) }, enabled = idle && relay.isNotBlank() && !state.busy, modifier = Modifier.testTag("new-connection")) {
                Text("Criar link de conexão")
            }
        }
        Text("O relé só guarda mensagens cifradas; ele não consegue ler os cards. As respostas por áudio passam por ele para virar texto.",
            style = MaterialTheme.typography.bodySmall)
    }
    confirm?.let { c ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Desconectar ${c.clientName ?: "este link"}?") },
            text = { Text("Os cards dele saem do aparelho, e ele deixa de conseguir mandar novos. Para voltar, crie outro link.") },
            confirmButton = { Button(onClick = { actions.remove(c.id, "Desconectado"); confirm = null }, modifier = Modifier.testTag("confirm-disconnect")) { Text("Desconectar") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Voltar") } },
        )
    }
}

/**
 * The microphone of the voice answers: whether the app may use it, the way to
 * allow it (or the app's system settings after a lasting refusal), and where the
 * audio goes.
 */
@Composable
private fun MicrophoneSection() {
    val context = LocalContext.current
    var tick by remember { mutableStateOf(0) }
    var refused by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val granted = remember(tick) { ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        // Refused for good: the system no longer asks, only its settings can allow it.
        refused = !ok && !canAskForMicrophone(context)
        tick++
    }
    Column(Modifier.fillMaxWidth().testTag("section-microphone"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionTitle("Microfone")
        Text(
            if (granted) "Liberado: segure o microfone de um campo de texto e fale. O texto aparece no campo para você conferir antes de enviar."
            else "Ainda não liberado. Sem ele, os campos de texto só aceitam o teclado.",
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("mic-state"),
        )
        if (!granted) {
            if (refused) {
                OutlinedButton(onClick = { openAppSettings(context) }, modifier = Modifier.testTag("mic-app-settings")) { Text("Abrir os ajustes do app") }
            } else {
                Button(onClick = { ask.launch(Manifest.permission.RECORD_AUDIO) }, modifier = Modifier.testTag("mic-permission")) { Text("Liberar o microfone") }
            }
        }
        Text("O áudio vai para o relé da conexão, que o transforma em texto e não guarda nada; o card recebe só o texto, marcado como áudio.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
