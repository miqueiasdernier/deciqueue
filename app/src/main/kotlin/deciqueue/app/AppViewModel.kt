package deciqueue.app

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import deciqueue.core.Action
import deciqueue.core.ActionBody
import deciqueue.core.Card
import deciqueue.core.DqClient
import deciqueue.core.FlushResult
import deciqueue.core.Outbox
import deciqueue.core.PairLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A card together with the source it came from: identity is (source, id). */
data class SourcedCard(val source: SourceConfig, val card: Card) {
    val key: String get() = source.id + "/" + card.id
}

data class UiState(
    val sources: List<SourceConfig> = emptyList(),
    val cards: List<SourcedCard> = emptyList(),
    val selected: String? = null,
    val pending: Int = 0,
    val busy: Boolean = false,
    val message: String? = null,
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val files = Files(app)
    private val outbox = Outbox(files.outboxStore)
    private val _state = MutableStateFlow(UiState(sources = files.loadSources(), pending = outbox.pending().size))
    val state: StateFlow<UiState> = _state

    init {
        refresh()
    }

    private fun client(s: SourceConfig) = DqClient(s.base, Vault.open(s.sealedCredential))

    fun pair(text: String) = io("Pareando…") {
        val link = PairLink.parse(text) ?: error("Isso não é um link de pareamento válido")
        val name = Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + Build.MODEL
        val discovery = runCatching { DqClient.discover(link.base) }.getOrNull()
        val response = DqClient(link.base).pair(link.code, name)
        val source = SourceConfig(
            id = response.source.name.lowercase().filter { it.isLetterOrDigit() } + "-" + response.deviceId,
            name = discovery?.name ?: response.source.name,
            base = link.base,
            deviceId = response.deviceId,
            sealedCredential = Vault.seal(response.credential),
        )
        val list = files.loadSources().filterNot { it.base == source.base } + source
        files.saveSources(list)
        _state.update { it.copy(sources = list) }
        load()
        "Pareado com ${source.name}"
    }

    /**
     * Pairs from a link that arrived by intent. A pairing code is single use, so
     * a link already handled (the process may be recreated with the same launch
     * intent) is ignored instead of showing a 404.
     */
    fun pairOnce(link: String) {
        val code = PairLink.parse(link)?.code ?: return pair(link)
        if (!files.markPairCodeUsed(code)) return
        pair(link)
    }

    fun refresh() = io(null) { load(); null }

    fun select(key: String?) = _state.update { it.copy(selected = key, message = null) }

    fun answer(c: SourcedCard, optionId: String?, text: String?) =
        send(c, Action.ANSWER) { copy(optionId = optionId, text = text?.takeIf { it.isNotBlank() }, fromAudio = false, expectedVersion = c.card.version) }

    fun skip(c: SourcedCard) = send(c, Action.SKIP) { this }

    fun snooze(c: SourcedCard, minutes: Int) = send(c, Action.SNOOZE) { copy(minutes = minutes) }

    fun requestContext(c: SourcedCard, text: String) = send(c, Action.REQUEST_CONTEXT) { copy(text = text, fromAudio = false) }

    fun forget(source: SourceConfig) = io("Removendo…") {
        runCatching { client(source).unpair() }
        val list = files.loadSources().filterNot { it.id == source.id }
        files.saveSources(list)
        _state.update { s -> s.copy(sources = list, cards = s.cards.filterNot { it.source.id == source.id }) }
        "Fonte removida"
    }

    /** Queue first (survives offline and restarts), then try to send. */
    private fun send(c: SourcedCard, action: String, body: ActionBody.() -> ActionBody) = io(null) {
        outbox.enqueue(c.source.id, c.card.id, action, body)
        _state.update { s -> s.copy(selected = null, cards = s.cards.filterNot { it.key == c.key && action != Action.SKIP }) }
        flush()
        load()
        null
    }

    private fun flush(): String? {
        val notes = mutableListOf<String>()
        for (s in files.loadSources()) {
            for (r in outbox.flush(s.id, client(s))) when (r) {
                is FlushResult.Rejected -> notes += "${s.name}: ${r.error.code} (${r.error.message})"
                is FlushResult.Deferred -> notes += "${s.name}: sem conexão, fica na fila"
                is FlushResult.Sent -> Unit
            }
        }
        return notes.firstOrNull()
    }

    private fun load() {
        val note = flush()
        val all = mutableListOf<SourcedCard>()
        val errors = mutableListOf<String>()
        for (s in files.loadSources()) {
            runCatching { client(s).cards().cards }
                .onSuccess { cards -> all += cards.map { SourcedCard(s, it) } }
                .onFailure { errors += "${s.name}: ${it.message}" }
        }
        val order = listOf("now", "today", "week", "whenever")
        val sorted = all.sortedWith(compareBy({ order.indexOf(it.card.urgency).let { i -> if (i < 0) 9 else i } }, { it.card.ref }))
        _state.update { it.copy(cards = sorted, pending = outbox.pending().size, message = note ?: errors.firstOrNull() ?: it.message) }
    }

    private fun io(busyText: String?, block: suspend () -> String?) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true, message = busyText ?: it.message) }
            val msg = withContext(Dispatchers.IO) { runCatching { block() }.getOrElse { it.message ?: it.toString() } }
            _state.update { it.copy(busy = false, message = msg ?: if (busyText != null) null else it.message) }
        }
    }
}
