package deciqueue.fake

import deciqueue.v1.Action
import deciqueue.v1.Actions
import deciqueue.v1.Card
import deciqueue.v1.CardAnswer
import deciqueue.v1.CardGone
import deciqueue.v1.CardLink
import deciqueue.v1.CardOption
import deciqueue.v1.ConnectionLink
import deciqueue.v1.ContextRequest
import deciqueue.v1.Envelope
import deciqueue.v1.Hello
import deciqueue.v1.Kinds
import deciqueue.v1.MailboxSide
import deciqueue.v1.Queue
import deciqueue.v1.QueueDeck
import deciqueue.v1.RelayClient
import deciqueue.v1.RelayException
import deciqueue.v1.Result
import deciqueue.v1.ResultError
import deciqueue.v1.Seal
import deciqueue.v1.States
import deciqueue.v1.Type
import java.time.Instant

/**
 * A complete contract v1 client kept in memory: the reference for client
 * authors and the other side of the app in tests. It pastes a link, says
 * hello, sends a few cards and the queue, and applies the app's actions with
 * the rules a real client has (version check, op_id replay, one answer).
 */
class FakeClient(link: ConnectionLink, val name: String = "Fake client") {
    private val relay = RelayClient(link.relay)
    val side = MailboxSide(relay, link.mailbox, link.key, relay.claim(link.mailbox, link.pairing).clientToken, Seal.TO_CLIENT)
    private val cards = linkedMapOf<String, Card>()
    private val order = mutableListOf<String>()
    private var onDesk: String? = null
    private val results = mutableMapOf<String, Result>()
    private var cursor = 0L
    val log = mutableListOf<String>()
    /** Cards the person deleted (decline): the owner would be told they chose not to answer. */
    val declined = mutableListOf<String>()

    fun start() {
        send(Type.HELLO, Hello(name, actions = Actions.optional))
        sample().forEach { add(it) }
        sendQueue()
    }

    fun add(card: Card) {
        cards[card.id] = card
        if (card.id !in order) order += card.id
        send(Type.CARD, card)
    }

    /** Reads and applies the app's actions; false when the app removed the mailbox. */
    fun poll(waitSeconds: Int = 20): Boolean {
        val (got, last) = try {
            side.receive(cursor, waitSeconds)
        } catch (e: RelayException) {
            if (e.status == 404) return false else throw e
        }
        for (e in got) if (e.type == Type.ACTION) handle(e.bodyAs(Action.serializer()))
        if (last > cursor) { side.ack(last); cursor = last }
        return true
    }

    private fun handle(a: Action) {
        results[a.opId]?.let { send(Type.RESULT, it); return }
        val r = apply(a)
        results[a.opId] = r
        log += "${a.action} ${a.cardId ?: ""} ${a.optionId ?: a.text ?: a.minutes ?: a.deck ?: ""}${if (a.fromAudio == true) " [audio]" else ""} -> ${if (r.ok) "ok" else r.error?.code}"
        println("  (version ${a.version ?: "-"})")
        println(log.last())
        send(Type.RESULT, r)
        // A deleted card leaves the queue for good, with its own reason (§4.3).
        r.card?.takeIf { r.ok && it.status == States.DECLINED }?.let { send(Type.CARD_GONE, CardGone(it.id, "declined: deleted by the person in the app")) }
        sendQueue()
    }

    private fun fail(a: Action, code: String, message: String) = Result(a.opId, false, error = ResultError(code, message))

    private fun apply(a: Action): Result {
        val card = a.cardId?.let { cards[it] }
        if (a.cardId != null && card == null) return fail(a, "not_found", "no such card")
        if (card != null && a.version != null && a.version != card.version && a.action != Actions.PRESENTED) {
            return fail(a, "version_changed", "the card changed; look at it again")
        }
        if (card != null && card.finished && a.action !in setOf(Actions.COMPLEMENT, Actions.PRESENTED, Actions.OPEN_LINK)) {
            return fail(a, "already_answered", "already answered")
        }
        fun changed(c: Card): Result {
            val next = c.copy(version = c.version + 1)
            cards[c.id] = next
            if (next.finished) order.remove(c.id)
            if (onDesk == c.id && next.status != States.ON_DESK) onDesk = null
            return Result(a.opId, true, card = next)
        }
        return when (a.action) {
            Actions.ANSWER -> {
                card!!
                val option = a.optionId?.let { id -> card.options.firstOrNull { it.id == id } ?: return fail(a, "invalid_value", "no such option") }
                if (option == null && a.text.isNullOrBlank()) return fail(a, "invalid_value", "an option or a text")
                if (option != null && a.text != null) return fail(a, "invalid_value", "an option or a text, not both")
                if (option == null && !card.takesText) return fail(a, "invalid_value", "this card takes one of its options, not a text")
                changed(card.copy(status = States.ANSWERED, answers = card.answers + CardAnswer(option?.id, option?.label, a.text, a.fromAudio == true, "app", Instant.now().toString())))
            }
            Actions.SNOOZE -> {
                val minutes = a.minutes ?: 240
                if (minutes !in 1..43200) return fail(a, "invalid_value", "minutes out of range")
                order.remove(card!!.id)
                changed(card.copy(status = States.SNOOZED, snoozedUntil = Instant.now().plusSeconds(minutes * 60L).toString()))
            }
            Actions.SKIP -> {
                order.remove(card!!.id); order += card.id
                changed(card.copy(status = States.OPEN, skipped = true))
            }
            Actions.MARK -> changed(card!!.copy(important = a.important ?: !card.important))
            Actions.REQUEST_CONTEXT -> {
                if (!card!!.canRequestContext) return fail(a, "not_actionable", "nobody to ask")
                order.remove(card.id)
                val r = changed(card.copy(status = States.AWAITING_CONTEXT, contextRequest = ContextRequest(a.text ?: "", Instant.now().toString())))
                // The owner replies a moment later: the card comes back with the reply.
                Thread {
                    Thread.sleep(3000)
                    val now = cards[card.id] ?: return@Thread
                    val back = now.copy(status = States.OPEN, version = now.version + 1, contextRequest = now.contextRequest?.copy(state = "answered", reply = "Reply from the fake owner."))
                    synchronized(this) { cards[card.id] = back; if (card.id !in order) order.add(0, card.id) }
                    send(Type.CARD, back); sendQueue()
                }.start()
                r
            }
            Actions.OPEN -> {
                val id = a.cardId ?: order.firstOrNull() ?: return fail(a, "not_found", "the deck is empty")
                onDesk = id
                changed(cards.getValue(id).copy(status = States.ON_DESK))
            }
            Actions.OPEN_LINK -> card?.link?.let { Result(a.opId, true, url = it.url + "?once=" + a.opId.take(8)) } ?: fail(a, "invalid_value", "no link")
            Actions.PRESENTED -> Result(a.opId, true)
            Actions.COMPLEMENT -> fail(a, "not_actionable", "the fake client takes no complements")
            Actions.DECLINE -> {
                // The owner would be told: the person deleted the card and chose not to answer.
                declined += card!!.id
                changed(card.copy(status = States.DECLINED))
            }
            else -> fail(a, "not_supported", a.action)
        }
    }

    fun remove(id: String, reason: String) {
        cards.remove(id); order.remove(id)
        send(Type.CARD_GONE, CardGone(id, reason)); sendQueue()
    }

    private fun sendQueue() {
        val open = order.filter { cards[it]?.finished == false }
        val waiting = cards.values.count { it.status == States.AWAITING_CONTEXT }
        send(Type.QUEUE, Queue(
            order = open, onDesk = onDesk ?: open.firstOrNull(),
            decks = listOf(
                QueueDeck("all", "All", open.size, true),
                QueueDeck("urgent", "Urgent", open.count { cards[it]?.urgency == "now" }, true),
                QueueDeck("waiting", "Waiting for context", waiting, false),
            ),
            counts = mapOf("open" to open.size, "awaiting_context" to waiting),
        ))
    }

    @Synchronized
    private inline fun <reified T> send(type: String, body: T) {
        side.send(Envelope(type = type, body = deciqueue.v1.V1Json.encodeToJsonElement(kotlinx.serialization.serializer<T>(), body)))
    }

    companion object {
        fun sample() = listOf(
            Card("f1", "F-1", owner = "Fake session", front = "Demo", question = "Which color for the new button?", context = "The button sits on the first screen.",
                kind = Kinds.CHOICE, options = listOf(CardOption("1", "Blue", "Matches the logo", recommended = true), CardOption("2", "Green"), CardOption("3", "Orange")),
                urgency = "now", status = States.OPEN, version = 1),
            Card("f2", "F-2", owner = "Fake session", question = "Ship the release today?", kind = Kinds.YES_NO,
                options = listOf(CardOption("yes", "Yes"), CardOption("no", "No")), urgency = "today", status = States.OPEN, version = 1),
            Card("f3", "F-3", owner = "Fake session", question = "What should the welcome message say?", kind = Kinds.OPEN,
                urgency = "week", effort = "medium", status = States.OPEN, version = 1),
            Card("f4", "F-4", owner = "Fake session", question = "Approve the plan after reading it?", kind = Kinds.READ,
                options = listOf(CardOption("ok", "Approve"), CardOption("redo", "Ask for changes")),
                link = CardLink("https://example.com/plan", "The plan", 5, protected = true), urgency = "whenever", status = States.OPEN, version = 1),
            Card("f5", "F-5", owner = "Fake session", question = "Which environment runs the migration?", kind = Kinds.CHOICE,
                options = listOf(CardOption("dev", "Development"), CardOption("prod", "Production")), customAnswer = false,
                urgency = "whenever", status = States.OPEN, version = 1),
        )
    }
}

/** `fake <link>`: pairs with the app that showed the link and serves until the mailbox is removed. */
fun main(args: Array<String>) {
    val link = args.firstOrNull()?.let { ConnectionLink.parse(it) } ?: run {
        System.err.println("usage: fake '<connection link shown by the app>'")
        kotlin.system.exitProcess(2)
    }
    val client = FakeClient(link)
    client.start()
    println("connected; waiting for actions")
    while (client.poll()) Unit
    println("the app removed the connection")
}
