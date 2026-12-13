package deciqueue.v1

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.IOException
import java.time.Instant
import java.util.UUID

/** Where a connection stands (app side of contract §1). */
object ConnectionStatus {
    /** The link is shown; no client has said hello yet. */
    const val WAITING = "waiting"
    /** A client said hello: the person accepts or declines. */
    const val ASKING = "asking"
    const val ACTIVE = "active"
    /** The client said goodbye, or the mailbox is gone. */
    const val ENDED = "ended"
}

/** One client paired with this app through one relay mailbox. */
@Serializable
data class AppConnection(
    val id: String,
    val relay: String,
    val mailbox: String,
    val key: String,
    @SerialName("app_token") val appToken: String,
    /** Kept until the client is accepted, so the link can be shown again. */
    val pairing: String? = null,
    @SerialName("pairing_expires_at") val pairingExpiresAt: String? = null,
    val status: String = ConnectionStatus.WAITING,
    @SerialName("client_name") val clientName: String? = null,
    val actions: List<String> = emptyList(),
    val cursor: Long = 0,
    /** Messages that arrived before the person accepted the client (§1). */
    val held: List<Envelope> = emptyList(),
    val cards: Map<String, Card> = emptyMap(),
    val queue: Queue? = null,
    /** Cards the person just acted on, hidden until the client answers. */
    val hidden: Set<String> = emptySet(),
    /** Card versions already reported as presented. */
    val presented: Map<String, Long> = emptyMap(),
    @SerialName("created_at") val createdAt: String = Instant.now().toString(),
    @SerialName("last_contact_at") val lastContactAt: String? = null,
    @SerialName("last_error") val lastError: String? = null,
) {
    val link: ConnectionLink?
        get() = pairing?.let { ConnectionLink(relay, mailbox, unb64.decode(key), it) }

    fun supports(action: String) = action == Actions.ANSWER || action in actions

    /** The open cards in the client's order, without those waiting for a result. */
    val ordered: List<Card>
        get() {
            val order = queue?.order ?: cards.values.filterNot { it.finished }.map { it.id }
            // A card known to be snoozed or waiting for context stays off the desk
            // even while the client's next queue is on its way.
            return order.mapNotNull { cards[it] }.filter { (it.status == States.OPEN || it.status == States.ON_DESK) && it.id !in hidden }
        }

    /** The card for the desk now: the client's choice when it has one (§4.4). */
    val desk: Card?
        get() = queue?.onDesk?.let { id -> ordered.firstOrNull { it.id == id } } ?: ordered.firstOrNull()
}

/** An action queued for a connection: kept until it reached the relay. */
@Serializable
data class PendingAction(
    @SerialName("connection_id") val connectionId: String,
    val action: Action,
    val attempts: Int = 0,
)

/** What the person sees after an action: an error, or a URL to open. */
@Serializable
data class Notice(
    @SerialName("connection_id") val connectionId: String,
    @SerialName("op_id") val opId: String,
    val action: String,
    val ok: Boolean,
    val url: String? = null,
    val code: String? = null,
    val message: String? = null,
)

@Serializable
data class AppState(
    val connections: List<AppConnection> = emptyList(),
    val outbox: List<PendingAction> = emptyList(),
    /** Actions already on the relay, by op_id, waiting for their result. */
    val awaiting: Map<String, Action> = emptyMap(),
    val notices: List<Notice> = emptyList(),
    /** Where the relays wake this app (a UnifiedPush endpoint), or null. */
    @SerialName("push_endpoint") val pushEndpoint: String? = null,
    /** The endpoint each connection's mailbox knows, by connection id. */
    @SerialName("push_registered") val pushRegistered: Map<String, String> = emptyMap(),
)

/** Where the app keeps its state (a private, encrypted file on Android; memory in tests). */
interface StateStore {
    fun load(): String?
    fun save(json: String)
}

class MemoryStateStore : StateStore {
    @Volatile private var value: String? = null
    override fun load() = value
    override fun save(json: String) { value = json }
}

/**
 * The app side of contract v1: creates connection links, accepts clients,
 * keeps their cards and queue from the mailbox, and sends the person's
 * actions through an outbox that survives restarts and lost networks.
 * Calls block; run them off the main thread. All state goes through [store].
 */
class AppEngine(
    private val store: StateStore,
    private val relayFor: (String) -> RelayClient = { RelayClient(it) },
) {
    private val lock = Any()
    private var state: AppState = store.load()?.let { runCatching { V1Json.decodeFromString<AppState>(it) }.getOrNull() } ?: AppState()

    /** Called after every change, from the thread that made it. */
    @Volatile var onChange: (AppState) -> Unit = {}

    fun state(): AppState = synchronized(lock) { state }

    fun connection(id: String): AppConnection? = state().connections.firstOrNull { it.id == id }

    private fun update(change: (AppState) -> AppState): AppState {
        val next = synchronized(lock) {
            state = change(state)
            store.save(V1Json.encodeToString(state))
            state
        }
        onChange(next)
        return next
    }

    private fun updateConnection(id: String, change: (AppConnection) -> AppConnection) = update { s ->
        s.copy(connections = s.connections.map { if (it.id == id) change(it) else it })
    }

    /** Creates a mailbox on [relay] and returns the new connection; its link is in [AppConnection.link]. */
    fun newConnection(relay: String): AppConnection {
        val base = relay.trim().trimEnd('/')
        require(ConnectionLink.isAllowedRelay(java.net.URI(base))) { "the relay must be https" }
        val (key, pairing) = ConnectionLink.newSecrets()
        val created = relayFor(base).create(ConnectionLink(base, "placeholder", key, pairing).pairingHash)
        val connection = AppConnection(
            id = "c-" + UUID.randomUUID().toString().take(8),
            relay = base, mailbox = created.mailbox, key = b64.encodeToString(key), appToken = created.appToken,
            pairing = pairing, pairingExpiresAt = created.pairingExpiresAt,
        )
        update { it.copy(connections = it.connections + connection) }
        registerPush()
        return connection
    }

    /**
     * Sets where the relays wake this app (null: nowhere) and tells every
     * live mailbox that does not know it yet. A mailbox the relay cannot be
     * reached for is retried on the next call.
     */
    fun setPush(endpoint: String?) {
        update { it.copy(pushEndpoint = endpoint) }
        registerPush()
    }

    /** Tells each live mailbox the current push endpoint, once. */
    fun registerPush() {
        val s = state()
        val endpoint = s.pushEndpoint ?: return
        for (c in s.connections) {
            if (c.status == ConnectionStatus.ENDED || s.pushRegistered[c.id] == endpoint) continue
            try {
                relayFor(c.relay).setPush(c.mailbox, c.appToken, endpoint)
                update { it.copy(pushRegistered = it.pushRegistered + (c.id to endpoint)) }
            } catch (e: IOException) {
                // Next time: the relay is down, or refuses this endpoint.
            }
        }
    }

    /** The person accepted the client: the held messages are applied in order. */
    fun accept(id: String) {
        updateConnection(id) { c ->
            if (c.status != ConnectionStatus.ASKING) return@updateConnection c
            c.held.fold(c.copy(status = ConnectionStatus.ACTIVE, held = emptyList(), pairing = null)) { acc, e -> apply(acc, e) }
        }
    }

    /** Declines the client, cancels a link not used yet, or disconnects: the mailbox is deleted. */
    fun remove(id: String) {
        val c = connection(id) ?: return
        try {
            relayFor(c.relay).delete(c.mailbox, c.appToken)
        } catch (e: RelayException) {
            if (e.status != 404 && e.status != 401) throw e
        }
        update { s ->
            s.copy(
                connections = s.connections.filterNot { it.id == id },
                outbox = s.outbox.filterNot { it.connectionId == id },
                notices = s.notices.filterNot { it.connectionId == id },
                pushRegistered = s.pushRegistered - id,
            )
        }
    }

    /**
     * Queues an action of the person and tries to send it. A card the person
     * answered, snoozed or skipped leaves the desk at once; it comes back if
     * the client refuses the action.
     */
    fun act(connectionId: String, action: Action): Action {
        val c = connection(connectionId) ?: error("unknown connection")
        require(c.status == ConnectionStatus.ACTIVE) { "connection not active" }
        require(c.supports(action.action)) { "${c.clientName} does not support ${action.action}" }
        update { s ->
            s.copy(
                outbox = s.outbox + PendingAction(connectionId, action),
                connections = s.connections.map {
                    if (it.id == connectionId && action.cardId != null && action.action in LEAVES_DESK) it.copy(hidden = it.hidden + action.cardId) else it
                },
            )
        }
        runCatching { flush(connectionId) }
        return action
    }

    /**
     * Turns a recording into text through the relay of [connectionId]. The
     * audio passes the relay and its transcription service and is not kept;
     * the text is what the person then sends, marked from_audio.
     */
    fun transcribe(connectionId: String, audio: ByteArray, contentType: String): String {
        val c = connection(connectionId) ?: error("unknown connection")
        return relayFor(c.relay).transcribe(c.mailbox, c.appToken, audio, contentType).trim()
    }

    /** Reports a card as shown, once per version, when the client wants to know. */
    fun presented(connectionId: String, card: Card) {
        // Check and record in one step: the screen may ask twice at the same time.
        var first = false
        updateConnection(connectionId) { c ->
            if (c.status != ConnectionStatus.ACTIVE || !c.supports(Actions.PRESENTED) || c.presented[card.id] == card.version) c
            else c.copy(presented = c.presented + (card.id to card.version)).also { first = true }
        }
        if (first) act(connectionId, Action(cardId = card.id, action = Actions.PRESENTED, version = card.version))
    }

    fun dismissNotice(opId: String) = update { s -> s.copy(notices = s.notices.filterNot { it.opId == opId }) }

    /** Sends the queued actions of a connection, in order; stops at the first network failure. */
    fun flush(connectionId: String) {
        val c = connection(connectionId) ?: return
        if (c.status != ConnectionStatus.ACTIVE) return
        val side = side(c)
        for (pending in state().outbox.filter { it.connectionId == connectionId }) {
            try {
                side.send(Envelope.of(Type.ACTION, Action.serializer(), pending.action))
            } catch (e: RelayException) {
                if (e.status == 404 || e.status == 401) {
                    end(connectionId, "the mailbox is gone")
                    return
                }
                if (!e.permanent) {
                    bump(pending); throw e
                }
                // Refused for good (too large…): drop it and tell the person.
                update { s ->
                    s.copy(
                        outbox = s.outbox.filterNot { it.action.opId == pending.action.opId },
                        notices = s.notices + Notice(connectionId, pending.action.opId, pending.action.action, false, code = e.code, message = e.message),
                    )
                }
                unhide(connectionId, pending.action.cardId)
                continue
            } catch (e: IOException) {
                bump(pending); throw e
            }
            update { s ->
                s.copy(
                    outbox = s.outbox.filterNot { it.action.opId == pending.action.opId },
                    awaiting = s.awaiting + (pending.action.opId to pending.action),
                )
            }
        }
    }

    private fun bump(p: PendingAction) = update { s ->
        s.copy(outbox = s.outbox.map { if (it.action.opId == p.action.opId) it.copy(attempts = it.attempts + 1) else it })
    }

    private fun unhide(connectionId: String, cardId: String?) {
        if (cardId != null) updateConnection(connectionId) { it.copy(hidden = it.hidden - cardId) }
    }

    /**
     * Reads the mailbox of a connection (waiting up to [waitSeconds] for a
     * message), applies what arrived, acknowledges it and sends the outbox.
     * Returns true when something arrived.
     */
    fun sync(connectionId: String, waitSeconds: Int = 0): Boolean {
        val c = connection(connectionId) ?: return false
        if (c.status == ConnectionStatus.ENDED) return false
        val side = side(c)
        val (envelopes, last) = try {
            side.receive(c.cursor, waitSeconds)
        } catch (e: RelayException) {
            if (e.status == 404 || e.status == 401) {
                end(connectionId, "the mailbox is gone"); return true
            }
            updateConnection(connectionId) { it.copy(lastError = e.message) }
            throw e
        }
        if (last > c.cursor || envelopes.isNotEmpty()) {
            updateConnection(connectionId) { current ->
                envelopes.fold(current.copy(cursor = last, lastContactAt = Instant.now().toString(), lastError = null)) { acc, e -> receive(acc, e) }
            }
            // Results answer actions: they also produce notices.
            envelopes.filter { it.type == Type.RESULT }.forEach { result(connectionId, it) }
            runCatching { side.ack(last) }
        }
        runCatching { flush(connectionId) }
        return envelopes.isNotEmpty()
    }

    private fun side(c: AppConnection) = MailboxSide(relayFor(c.relay), c.mailbox, unb64.decode(c.key), c.appToken, Seal.TO_APP)

    private fun end(connectionId: String, reason: String) = updateConnection(connectionId) {
        it.copy(status = ConnectionStatus.ENDED, lastError = reason, cards = emptyMap(), queue = null, held = emptyList())
    }

    /** One message, before or after the person accepted the client. */
    private fun receive(c: AppConnection, e: Envelope): AppConnection = when {
        e.type == Type.GOODBYE -> c.copy(status = ConnectionStatus.ENDED, cards = emptyMap(), queue = null, held = emptyList(), lastError = "the client disconnected")
        e.type == Type.HELLO -> {
            val hello = runCatching { e.bodyAs(Hello.serializer()) }.getOrNull()
            when {
                hello == null -> c
                c.status == ConnectionStatus.WAITING -> c.copy(status = ConnectionStatus.ASKING, clientName = hello.name, actions = hello.actions)
                else -> c.copy(clientName = if (c.status == ConnectionStatus.ACTIVE) c.clientName else hello.name, actions = hello.actions)
            }
        }
        c.status == ConnectionStatus.ACTIVE -> apply(c, e)
        c.status == ConnectionStatus.ASKING -> c.copy(held = c.held + e)
        else -> c
    }

    /** Applies a client message to an accepted connection. */
    private fun apply(c: AppConnection, e: Envelope): AppConnection = runCatching {
        when (e.type) {
            Type.CARD -> withCard(c, e.bodyAs(Card.serializer()))
            Type.CARD_GONE -> e.bodyAs(CardGone.serializer()).id.let { id -> c.copy(cards = c.cards - id, hidden = c.hidden - id, presented = c.presented - id) }
            // The client's new order decides; only cards with an action still in flight stay hidden.
            Type.QUEUE -> c.copy(queue = e.bodyAs(Queue.serializer()), hidden = c.hidden.filter { inFlight(c.id, it) }.toSet())
            Type.RESULT -> e.bodyAs(Result.serializer()).let { r ->
                val withCard = r.card?.let { withCard(c, it) } ?: c
                val cardId = r.card?.id ?: state().awaiting[r.opId]?.cardId
                // Refused: the card comes back at once. Otherwise (skipped to the back included) it stays hidden
                // until the client's next queue says where it goes; the old queue still has it on the desk.
                if (!r.ok && cardId != null) withCard.copy(hidden = withCard.hidden - cardId) else withCard
            }
            else -> c
        }
    }.getOrDefault(c)

    private fun inFlight(connectionId: String, cardId: String): Boolean {
        val s = state()
        return s.outbox.any { it.connectionId == connectionId && it.action.cardId == cardId && it.action.action in LEAVES_DESK } ||
            s.awaiting.values.any { it.cardId == cardId && it.action in LEAVES_DESK }
    }

    /** Keeps the highest version of a card (§4.2); a finished card leaves. */
    private fun withCard(c: AppConnection, card: Card): AppConnection {
        val old = c.cards[card.id]
        if (old != null && old.version > card.version) return c
        if (card.finished) return c.copy(cards = c.cards - card.id, hidden = c.hidden - card.id)
        // A hidden card stays hidden on a new version: only the next queue (sent whenever the order
        // changes, §4.4) brings it back, where the client put it.
        return c.copy(cards = c.cards + (card.id to card))
    }

    private fun result(connectionId: String, e: Envelope) {
        val r = runCatching { e.bodyAs(Result.serializer()) }.getOrNull() ?: return
        update { s ->
            val action = s.awaiting[r.opId]
            val kind = action?.action ?: ""
            val notice = when {
                !r.ok -> Notice(connectionId, r.opId, kind, false, code = r.error?.code, message = r.error?.message)
                r.url != null -> Notice(connectionId, r.opId, kind, true, url = r.url)
                else -> null
            }
            s.copy(awaiting = s.awaiting - r.opId, notices = if (notice != null && kind != Actions.PRESENTED) s.notices + notice else s.notices)
        }
    }

    companion object {
        val LEAVES_DESK = setOf(Actions.ANSWER, Actions.SNOOZE, Actions.SKIP, Actions.REQUEST_CONTEXT, Actions.DECLINE)
    }
}
