package deciqueue.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import deciqueue.v1.Action
import deciqueue.v1.Actions
import deciqueue.v1.AppConnection
import deciqueue.v1.AppEngine
import deciqueue.v1.AppState
import deciqueue.v1.Card
import deciqueue.v1.ConnectionStatus
import deciqueue.v1.RelayException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.coroutineContext

/** A card with the connection it came from: identity is (connection, card id). */
data class DeskCard(val connection: AppConnection, val card: Card) {
    val key: String get() = connection.id + "/" + card.id
}

data class UiState(
    val app: AppState = AppState(),
    val relay: String = "",
    val busy: Boolean = false,
    val message: String? = null,
    /** The connection whose link is on screen right after it was created. */
    val showing: String? = null,
    /** A card the person picked from the list, shown instead of the desk. */
    val picked: String? = null,
) {
    val connections: List<AppConnection> get() = app.connections
    val asking: AppConnection? get() = connections.firstOrNull { it.status == ConnectionStatus.ASKING }
    private val active: List<AppConnection> get() = connections.filter { it.status == ConnectionStatus.ACTIVE }

    /** One card at a time: each client's desk card, the most urgent first, ties by connection order. */
    val desk: DeskCard?
        get() {
            picked?.let { key -> (all + aside).firstOrNull { it.key == key }?.let { return it } }
            return active.mapNotNull { c -> c.desk?.let { DeskCard(c, it) } }
                .minByOrNull { URGENCY.indexOf(it.card.urgency).let { i -> if (i < 0) 9 else i } }
        }

    /** Every card in a client's queue, per client in the client's order. */
    val all: List<DeskCard> get() = active.flatMap { c -> c.ordered.map { DeskCard(c, it) } }

    /** Cards known but out of the queue (waiting for context, snoozed). */
    val aside: List<DeskCard>
        get() = active.flatMap { c ->
            val inOrder = c.ordered.map { it.id }.toSet()
            c.cards.values.filter { it.id !in inOrder && !it.finished && it.id !in c.hidden }.map { DeskCard(c, it) }
        }

    companion object {
        val URGENCY = listOf("now", "today", "week", "whenever")
    }
}

class AppViewModel(app: Application) : AndroidViewModel(app), AppActions {
    private val prefs = Prefs(app)
    private val engine = (app as DeciQueueApp).engine
    private val _state = MutableStateFlow(UiState(app = engine.state(), relay = prefs.relay))
    val state: StateFlow<UiState> = _state
    private val loops = mutableMapOf<String, Job>()
    @Volatile private var started = false

    init {
        engine.onChange = { s ->
            _state.update { it.copy(app = s) }
            if (started) ensureLoops(s)
        }
    }

    /** While the app is on screen, every live connection keeps a long poll open on its mailbox. */
    fun onStart() {
        started = true
        DeciQueueApp.visible = true
        Notifier.markSeen(getApplication(), engine)
        ensureLoops(engine.state())
    }

    fun onStop() {
        started = false
        DeciQueueApp.visible = false
        Notifier.markSeen(getApplication(), engine)
        synchronized(loops) {
            loops.values.forEach { it.cancel() }
            loops.clear()
        }
    }

    private fun ensureLoops(s: AppState) = synchronized(loops) {
        val live = s.connections.filter { it.status != ConnectionStatus.ENDED }.map { it.id }.toSet()
        (loops.keys - live).forEach { loops.remove(it)?.cancel() }
        for (id in live - loops.keys) loops[id] = viewModelScope.launch(Dispatchers.IO) { syncLoop(id) }
    }

    private suspend fun syncLoop(id: String) {
        var backoff = 1000L
        while (coroutineContext.isActive) {
            val c = engine.connection(id) ?: return
            if (c.status == ConnectionStatus.ENDED) return
            try {
                engine.sync(id, waitSeconds = 20)
                backoff = 1000L
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(30_000L)
            }
        }
    }

    override fun newConnection(relay: String) = io("Criando o link…") {
        prefs.relay = relay.trim()
        _state.update { it.copy(relay = relay.trim()) }
        val c = engine.newConnection(relay)
        _state.update { it.copy(showing = c.id) }
        null
    }

    override fun showLink(id: String) = _state.update { it.copy(showing = id) }

    /** What has to hold for a card to notify while the app is closed (Connections screen). */
    fun notifyHealth(): List<NotifyHealth.Check> = NotifyHealth.checks(getApplication(), engine)

    /** Tells the relays the push endpoint again (after a refusal or a relay that was down). */
    override fun retryPush() = io(null) { engine.registerPush(); null }

    override fun closeLink() = _state.update { it.copy(showing = null) }

    override fun accept(id: String) = io(null) { engine.accept(id); engine.flush(id); null }

    override fun remove(id: String, done: String) = io("…") {
        engine.remove(id)
        _state.update { it.copy(showing = if (it.showing == id) null else it.showing) }
        done
    }

    /** Shows a card from the list and asks its client to put it on the desk. */
    override fun pick(c: DeskCard?) {
        _state.update { it.copy(picked = c?.key, message = null) }
        if (c != null && c.connection.supports(Actions.OPEN)) io(null) {
            engine.act(c.connection.id, Action(cardId = c.card.id, action = Actions.OPEN)); null
        }
    }

    override fun presented(c: DeskCard) = io(null) { engine.presented(c.connection.id, c.card); null }

    override fun answerOption(c: DeskCard, optionId: String) =
        act(c, Action(cardId = c.card.id, action = Actions.ANSWER, optionId = optionId, version = c.card.version, fromAudio = false))

    override fun answerText(c: DeskCard, text: String, fromAudio: Boolean) {
        act(c, Action(cardId = c.card.id, action = Actions.ANSWER, text = text.trim(), version = c.card.version, fromAudio = fromAudio))
        if (fromAudio) spoken("Enviado por áudio", c, text)
    }

    /** Shows what was understood and sent, so the person can check it afterwards. */
    private fun spoken(what: String, c: DeskCard, text: String) =
        _state.update { it.copy(message = "$what (${c.card.ref}): «${text.trim()}»") }

    /**
     * Turns a recording into text through the card's relay and calls [done]
     * on the main thread. The recording is not kept anywhere.
     */
    override fun transcribe(c: DeskCard, audio: ByteArray, contentType: String, done: (Result<String>) -> Unit) =
        transcribeOn(c.connection.id, audio, contentType, done)

    override fun transcribeOn(connectionId: String, audio: ByteArray, contentType: String, done: (Result<String>) -> Unit) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    Result.success(engine.transcribe(connectionId, audio, contentType))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RelayException) {
                    Result.failure(IOException(when (e.code) {
                        "transcription_unavailable" -> "O relé não tem transcrição de áudio ligada. Escreva em vez de falar."
                        "too_many_transcriptions" -> "Muitos áudios nesta hora. Escreva ou tente mais tarde."
                        "too_large" -> "O áudio ficou longo demais. Grave um mais curto."
                        else -> "Não deu para transcrever (${e.code}). Tente de novo ou escreva."
                    }))
                } catch (e: IOException) {
                    Result.failure(IOException("Sem conexão com o relé. Tente de novo ou escreva."))
                } catch (e: Exception) {
                    Result.failure(IOException("Não deu para transcrever. Tente de novo ou escreva."))
                }
            }
            done(result)
        }
    }

    override fun skip(c: DeskCard) = act(c, Action(cardId = c.card.id, action = Actions.SKIP, version = c.card.version))

    override fun snooze(c: DeskCard, minutes: Int) = act(c, Action(cardId = c.card.id, action = Actions.SNOOZE, minutes = minutes, version = c.card.version))

    override fun requestContext(c: DeskCard, text: String, fromAudio: Boolean) {
        act(c, Action(cardId = c.card.id, action = Actions.REQUEST_CONTEXT, text = text.trim(), version = c.card.version, fromAudio = fromAudio))
        if (fromAudio) spoken("Pedido por áudio", c, text)
    }

    override fun decline(c: DeskCard) = act(c, Action(cardId = c.card.id, action = Actions.DECLINE, version = c.card.version))

    override fun mark(c: DeskCard) = act(c, Action(cardId = c.card.id, action = Actions.MARK, important = !c.card.important))

    override fun openLink(c: DeskCard) = act(c, Action(cardId = c.card.id, action = Actions.OPEN_LINK))

    override fun dismiss(opId: String) = io(null) { engine.dismissNotice(opId); null }

    private fun act(c: DeskCard, action: Action) {
        if (action.action in AppEngine.LEAVES_DESK) _state.update { it.copy(picked = null) }
        io(null) { engine.act(c.connection.id, action); null }
    }

    private fun io(busyText: String?, block: suspend () -> String?) {
        viewModelScope.launch {
            if (busyText != null) _state.update { it.copy(busy = true, message = busyText) }
            val msg = withContext(Dispatchers.IO) {
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RelayException) {
                    "O relé recusou: ${e.code}"
                } catch (e: IOException) {
                    "Sem conexão com o relé. Tente de novo."
                } catch (e: java.net.URISyntaxException) {
                    "Endereço do relé inválido. Exemplo: https://relé.exemplo.com"
                } catch (e: IllegalArgumentException) {
                    if (e.message?.contains("https") == true) "O relé precisa usar https (http só vale para 127.0.0.1, em testes)."
                    else e.message ?: e.toString()
                } catch (e: Exception) {
                    e.message ?: e.toString()
                }
            }
            _state.update { it.copy(busy = false, message = msg ?: if (busyText != null) null else it.message) }
        }
    }
}
