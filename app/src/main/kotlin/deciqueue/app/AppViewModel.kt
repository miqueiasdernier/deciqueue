package deciqueue.app

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import deciqueue.core.Action
import deciqueue.core.ActionBody
import deciqueue.core.Card
import deciqueue.core.DqClient
import deciqueue.core.DqException
import deciqueue.core.PairPoll
import deciqueue.core.PairResponse
import deciqueue.core.FlushResult
import deciqueue.core.Outbox
import deciqueue.core.PairLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant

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
    val pairing: Pairing? = null,
)

/** A pairing request waiting for the owner to type [userCode] in the source. */
data class Pairing(val sourceName: String, val origin: String, val userCode: String)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val files = Files(app)
    private val outbox = Outbox(files.outboxStore)
    private val _state = MutableStateFlow(UiState(sources = files.loadSources(), pending = outbox.pending().size))
    val state: StateFlow<UiState> = _state

    init {
        refresh()
    }

    private fun client(s: SourceConfig) = DqClient(s.base, Vault.open(s.sealedCredential))

    private val deviceName: String
        get() = Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + Build.MODEL

    private var pairJob: Job? = null

    /**
     * Connects to the source at [address] (spec §3.1): asks it for a code, shows
     * the code and waits until the owner types it in the source.
     */
    fun connect(address: String) {
        pairJob?.cancel()
        pairJob = viewModelScope.launch {
            _state.update { it.copy(busy = true, message = "Conectando…", pairing = null) }
            val msg = withContext(Dispatchers.IO) {
                runCatching { connectAndWait(address) }.getOrElse { e ->
                    when {
                        e is kotlinx.coroutines.CancellationException -> throw e
                        e is DqException && e.status == 410 -> "O código expirou. Toque em Conectar de novo."
                        e is DqException && e.status == 429 -> "A fonte está com muitos pedidos esperando. Tente daqui a alguns minutos."
                        e is IOException && e !is DqException -> "Não consegui falar com esse endereço. Confira e tente de novo."
                        else -> e.message ?: e.toString()
                    }
                }
            }
            _state.update { it.copy(busy = false, pairing = null, message = msg) }
        }
    }

    fun cancelPairing() {
        pairJob?.cancel()
        _state.update { it.copy(busy = false, pairing = null, message = null) }
    }

    private suspend fun connectAndWait(address: String): String {
        val origin = PairLink.originOf(address) ?: error("Endereço inválido. Exemplo: exemplo.com.br")
        val discovery = DqClient.discover(origin)
        if ("code" !in discovery.pairing) error("${discovery.name} não mostra código; peça um link de pareamento a ela.")
        val anonymous = DqClient(discovery.base)
        val start = anonymous.pairStart(deviceName)
        _state.update { it.copy(busy = false, message = null, pairing = Pairing(discovery.name, origin, start.userCode)) }
        val expires = runCatching { Instant.parse(start.expiresAt) }.getOrElse { Instant.now().plusSeconds(600) }
        val interval = start.interval.coerceIn(1, 30) * 1000L
        while (Instant.now().isBefore(expires)) {
            delay(interval)
            val poll = try {
                anonymous.pairPoll(start.deviceCode)
            } catch (e: IOException) {
                if (e is DqException) throw e
                continue // no network for a moment: keep waiting until the code expires
            }
            if (poll is PairPoll.Paired) {
                val source = saveSource(discovery.base, discovery.name, poll.response)
                load()
                return "Pareado com ${source.name}"
            }
        }
        return "O código expirou. Toque em Conectar de novo."
    }

    private fun saveSource(base: String, name: String?, response: PairResponse): SourceConfig {
        val source = SourceConfig(
            id = response.source.name.lowercase().filter { it.isLetterOrDigit() } + "-" + response.deviceId,
            name = name ?: response.source.name,
            base = base,
            deviceId = response.deviceId,
            sealedCredential = Vault.seal(response.credential),
        )
        val list = files.loadSources().filterNot { it.base == source.base } + source
        files.saveSources(list)
        _state.update { it.copy(sources = list) }
        return source
    }

    fun pair(text: String) = io("Pareando…") {
        val link = PairLink.parse(text) ?: error("Isso não é um link de pareamento válido")
        val discovery = runCatching { DqClient.discover(link.base) }.getOrNull()
        val response = DqClient(link.base).pair(link.code, deviceName)
        val source = saveSource(link.base, discovery?.name, response)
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
