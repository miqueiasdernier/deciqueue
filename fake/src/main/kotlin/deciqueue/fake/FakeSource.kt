package deciqueue.fake

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import deciqueue.core.ActionBody
import deciqueue.core.Answer
import deciqueue.core.Card
import deciqueue.core.CardPage
import deciqueue.core.Deck
import deciqueue.core.Discovery
import deciqueue.core.DqJson
import deciqueue.core.ErrorBody
import deciqueue.core.ErrorDetail
import deciqueue.core.Kind
import deciqueue.core.Option
import deciqueue.core.Owner
import deciqueue.core.PROTOCOL
import deciqueue.core.PairRequest
import deciqueue.core.PairResponse
import deciqueue.core.SourceInfo
import deciqueue.core.Status
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Seed for a new card on the fake source (admin endpoint, not part of dq/1). */
@Serializable
data class NewCard(
    val question: String,
    val kind: String = Kind.CHOICE,
    val options: List<Option> = emptyList(),
    val context: String? = null,
    val urgency: String = "today",
    val effort: String = "quick",
    val owner: String = "fake-agent",
)

@Serializable
data class PairCode(val code: String, val link: String)

private class ApiError(val status: Int, val code: String, message: String) : Exception(message)

/**
 * A complete, in-memory dq/1 source. It is the reference for the conformance
 * suite and the backend of app tests in the emulator (reached with adb reverse).
 *
 * Besides the protocol it exposes two admin routes, accepted only from
 * loopback: `POST /_fake/pair-code` and `POST /_fake/cards`.
 */
class FakeSource(port: Int = 0, private val name: String = "Fake") {
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0)
    private val lock = Object()
    private val random = SecureRandom()

    private val cards = linkedMapOf<String, Card>()
    private val changedAt = mutableMapOf<String, Long>()
    private var seq = 0L
    private var nextNumber = 1
    private val pairCodes = mutableMapOf<String, Instant>()
    private val credentials = mutableMapOf<String, String>() // sha256(credential) -> device id
    private val ops = mutableMapOf<String, Pair<String, String>>() // op_id -> (fingerprint, card JSON)

    val port: Int get() = server.address.port
    val origin: String get() = "http://127.0.0.1:$port"
    val base: String get() = "$origin/dq/1"

    init {
        server.executor = Executors.newCachedThreadPool { r -> Thread(r, "fake-dq").apply { isDaemon = true } }
        server.createContext("/") { ex -> handle(ex) }
    }

    fun start(): FakeSource = apply { server.start() }
    fun stop() = server.stop(0)

    // ---- admin, also used directly by tests ----

    fun newPairCode(): PairCode = synchronized(lock) {
        val code = (1..8).map { "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"[random.nextInt(32)] }.joinToString("")
        pairCodes[code] = Instant.now().plusSeconds(600)
        PairCode(code, "deciqueue://pair?base=" + java.net.URLEncoder.encode(base, Charsets.UTF_8) + "&code=$code")
    }

    fun addCard(seed: NewCard): Card = synchronized(lock) {
        val n = nextNumber++
        val options = when {
            seed.kind == Kind.YES_NO && seed.options.isEmpty() -> listOf(Option("yes", "Sim", true), Option("no", "Não"))
            else -> seed.options
        }
        val card = Card(
            id = "c$n", ref = "F-$n", question = seed.question, context = seed.context, kind = seed.kind,
            options = options, urgency = seed.urgency, effort = seed.effort, owner = Owner(seed.owner),
            status = Status.OPEN, version = 1, url = "$origin/d/F-$n", updatedAt = Instant.now().toString(),
        )
        put(card)
        card
    }

    fun cardById(id: String): Card? = synchronized(lock) { cards[id] }

    private fun put(card: Card) {
        cards[card.id] = card
        changedAt[card.id] = ++seq
        lock.notifyAll()
    }

    // ---- HTTP ----

    private fun handle(ex: HttpExchange) {
        try {
            val path = ex.requestURI.path
            val method = ex.requestMethod
            when {
                path == "/.well-known/decision-queue" && method == "GET" -> json(ex, 200, DqJson.encodeToString(
                    Discovery(PROTOCOL, name, "/dq/1", listOf("answer", "complement", "request_context", "skip",
                        "snooze", "mark", "presented", "events"))))
                path == "/_fake/pair-code" && method == "POST" -> { loopbackOnly(ex); json(ex, 201, DqJson.encodeToString(newPairCode())) }
                path == "/_fake/cards" && method == "POST" -> { loopbackOnly(ex); json(ex, 201, DqJson.encodeToString(addCard(DqJson.decodeFromString(body(ex))))) }
                path == "/dq/1/pair" && method == "POST" -> pair(ex)
                path.startsWith("/dq/1/") -> {
                    val device = authenticate(ex)
                    route(ex, device, method, path.removePrefix("/dq/1/").trimEnd('/').split('/'))
                }
                else -> throw ApiError(404, "not_found", "no route $method $path")
            }
        } catch (e: ApiError) {
            json(ex, e.status, DqJson.encodeToString(ErrorBody(ErrorDetail(e.code, e.message ?: ""))))
        } catch (e: kotlinx.serialization.SerializationException) {
            json(ex, 400, DqJson.encodeToString(ErrorBody(ErrorDetail("invalid_request", e.message ?: ""))))
        } catch (e: java.io.IOException) {
            // client went away (SSE)
        } finally {
            ex.close()
        }
    }

    private fun route(ex: HttpExchange, device: String, method: String, parts: List<String>) {
        when {
            method == "GET" && parts == listOf("cards") -> listCards(ex)
            method == "GET" && parts.size == 2 && parts[0] == "cards" -> json(ex, 200, DqJson.encodeToString(
                cardById(parts[1]) ?: throw ApiError(404, "not_found", "no card ${parts[1]}")))
            method == "POST" && parts.size == 3 && parts[0] == "cards" -> act(ex, parts[1], parts[2])
            method == "GET" && parts == listOf("events") -> events(ex)
            method == "DELETE" && parts == listOf("device") -> {
                synchronized(lock) { credentials.values.removeIf { it == device } }
                ex.sendResponseHeaders(204, -1)
            }
            else -> throw ApiError(404, "not_found", "no route $method /dq/1/${parts.joinToString("/")}")
        }
    }

    private fun pair(ex: HttpExchange) {
        val req: PairRequest = DqJson.decodeFromString(body(ex))
        val response = synchronized(lock) {
            val expires = pairCodes.remove(req.code) ?: throw ApiError(404, "not_found", "unknown pairing code")
            if (Instant.now().isAfter(expires)) throw ApiError(410, "code_expired", "pairing code expired")
            val bytes = ByteArray(32).also { random.nextBytes(it) }
            val credential = "fkdv1_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            val deviceId = "dev${credentials.size + 1}"
            credentials[sha256(credential)] = deviceId
            PairResponse(deviceId, credential, listOf("decisions:read", "decisions:answer"), SourceInfo(name))
        }
        json(ex, 201, DqJson.encodeToString(response))
    }

    private fun authenticate(ex: HttpExchange): String {
        val header = ex.requestHeaders.getFirst("Authorization") ?: ""
        if (!header.startsWith("Bearer ")) throw ApiError(401, "unauthenticated", "missing credential")
        return synchronized(lock) { credentials[sha256(header.removePrefix("Bearer ").trim())] }
            ?: throw ApiError(401, "unauthenticated", "unknown or revoked credential")
    }

    private fun listCards(ex: HttpExchange) {
        val q = query(ex)
        val page = synchronized(lock) {
            val since = q["since"]?.let { it.toLongOrNull() ?: throw ApiError(410, "cursor_expired", "bad cursor") }
            val all = cards.values.toList()
            val selected = if (since == null) all.filterNot { it.finished }
            else all.filter { (changedAt[it.id] ?: 0) > since }
            val open = all.filterNot { it.finished }
            val decks = listOf(
                Deck("all", "Todos", open.size),
                Deck("urgent", "Urgentes", open.count { it.urgency == "now" }),
                Deck("quick", "Rápidos", open.count { it.effort == "quick" }),
            )
            val byDeck = when (q["deck"]) {
                null, "all" -> selected
                "urgent" -> selected.filter { it.urgency == "now" }
                "quick" -> selected.filter { it.effort == "quick" }
                else -> throw ApiError(404, "not_found", "unknown deck")
            }
            CardPage(byDeck, decks, seq.toString())
        }
        json(ex, 200, DqJson.encodeToString(page))
    }

    private fun act(ex: HttpExchange, id: String, action: String) {
        val raw = body(ex)
        val req: ActionBody = DqJson.decodeFromString(raw)
        if (req.opId.isBlank()) throw ApiError(400, "invalid_request", "op_id is required")
        val fingerprint = "$id/$action"
        val result = synchronized(lock) {
            ops[req.opId]?.let { (fp, cardJson) ->
                if (fp != fingerprint) throw ApiError(409, "op_id_reused", "op_id was used for another action")
                return@synchronized cardJson
            }
            val card = cards[id] ?: throw ApiError(404, "not_found", "no card $id")
            if (req.expectedVersion != null && req.expectedVersion != card.version)
                throw ApiError(409, "version_conflict", "card is at version ${card.version}")
            val updated = apply(card, action, req)
            put(updated)
            DqJson.encodeToString(updated).also { ops[req.opId] = fingerprint to it }
        }
        json(ex, 200, result)
    }

    private fun apply(card: Card, action: String, req: ActionBody): Card {
        val now = Instant.now().toString()
        fun requireActionable() {
            if (card.status == Status.ANSWERED) throw ApiError(409, "already_answered", "card already answered")
            if (!card.actionable) throw ApiError(409, "not_actionable", "card is ${card.status}")
        }
        fun text(min: Int = 0, max: Int = 4000): String? {
            val t = req.text?.trim()?.takeIf { it.isNotEmpty() }
            if ((t?.length ?: 0) > max) throw ApiError(422, "validation_failed", "text longer than $max")
            if (min > 0 && t == null) throw ApiError(422, "validation_failed", "text is required")
            return t
        }
        val bumped = card.copy(version = card.version + 1, updatedAt = now)
        return when (action) {
            "answer" -> {
                requireActionable()
                val t = text()
                val option = req.optionId?.let { oid -> card.options.firstOrNull { it.id == oid }
                    ?: if (card.kind == Kind.READ && oid == "read") Option("read", "Li") else throw ApiError(422, "validation_failed", "unknown option $oid") }
                when (card.kind) {
                    Kind.OPEN -> if (t == null) throw ApiError(422, "validation_failed", "an open card needs text")
                    Kind.YES_NO -> if (option == null) throw ApiError(422, "validation_failed", "pick yes or no")
                    else -> if (option == null && t == null) throw ApiError(422, "validation_failed", "pick an option or write")
                }
                bumped.copy(status = Status.ANSWERED, answer = Answer(option?.id, option?.label, t, req.fromAudio ?: false, "app", now))
            }
            "complement" -> {
                if (card.status != Status.ANSWERED) throw ApiError(409, "not_actionable", "only an answered card takes a complement")
                val t = text(min = 1)
                bumped.copy(answer = card.answer?.copy(text = listOfNotNull(card.answer?.text, t).joinToString("\n")))
            }
            "request-context" -> { requireActionable(); text(min = 1); bumped.copy(status = Status.AWAITING_CONTEXT) }
            "skip" -> { requireActionable(); bumped }
            "snooze" -> {
                requireActionable()
                val m = req.minutes ?: 240
                if (m !in 1..43200) throw ApiError(422, "validation_failed", "minutes out of range")
                bumped.copy(status = Status.SNOOZED)
            }
            "mark" -> bumped.copy(important = req.important ?: !card.important)
            "presented" -> { requireActionable(); bumped.copy(status = Status.OPEN) }
            else -> throw ApiError(404, "not_found", "unknown action $action")
        }
    }

    private fun events(ex: HttpExchange) {
        var cursor = (ex.requestHeaders.getFirst("Last-Event-ID") ?: query(ex)["since"])?.toLongOrNull() ?: synchronized(lock) { seq }
        ex.responseHeaders.add("Content-Type", "text/event-stream")
        ex.responseHeaders.add("Cache-Control", "no-cache")
        ex.sendResponseHeaders(200, 0)
        val out = ex.responseBody
        while (true) {
            val batch = synchronized(lock) {
                if (seq <= cursor) lock.wait(TimeUnit.SECONDS.toMillis(15))
                cards.values.filter { (changedAt[it.id] ?: 0) > cursor }.sortedBy { changedAt[it.id] }
                    .map { changedAt[it.id]!! to it }
            }
            if (batch.isEmpty()) out.write("event: ping\ndata:\n\n".toByteArray())
            for ((s, card) in batch) {
                out.write("id: $s\nevent: card\ndata: ${DqJson.encodeToString(card)}\n\n".toByteArray())
                cursor = s
            }
            out.flush()
        }
    }

    // ---- helpers ----

    private fun loopbackOnly(ex: HttpExchange) {
        if (!ex.remoteAddress.address.isLoopbackAddress) throw ApiError(403, "forbidden", "admin route")
    }

    private fun body(ex: HttpExchange): String = ex.requestBody.readNBytes(64 * 1024).toString(Charsets.UTF_8)

    private fun query(ex: HttpExchange): Map<String, String> = (ex.requestURI.rawQuery ?: "").split('&')
        .filter { it.contains('=') }
        .associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8) }

    private fun json(ex: HttpExchange, status: Int, text: String) {
        val bytes = text.toByteArray()
        ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.write(bytes)
    }

    private fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
