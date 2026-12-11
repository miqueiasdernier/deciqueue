package deciqueue.relay

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.Executors

/**
 * Reference relay (contract §6), in memory. It backs the tests and local
 * development; the production relay implements the same API.
 */
class RelayServer(
    port: Int = 0,
    host: String = "127.0.0.1",
    private val clock: () -> Instant = Instant::now,
) {
    private val server = HttpServer.create(InetSocketAddress(host, port), 0)
    private val lock = Object()
    private val random = SecureRandom()
    private val mailboxes = mutableMapOf<String, Mailbox>()
    private val pushPool = Executors.newSingleThreadExecutor { Thread(it, "relay-push").apply { isDaemon = true } }

    /** Wake-ups posted to push endpoints, for tests. */
    val pushes = mutableListOf<String>()

    val port: Int get() = server.address.port
    val url: String get() = "http://127.0.0.1:$port"

    private class Mailbox(val id: String, val pairingHash: String, val pairingExpires: Instant, val appToken: String) {
        var clientToken: String? = null
        val queues = mapOf(TO_APP to Direction(), TO_CLIENT to Direction())
        var pushEndpoint: String? = null
        var lastPush: Instant = Instant.EPOCH
    }

    private class Direction {
        var nextSeq = 1L
        val messages = ArrayDeque<Triple<Long, String, Instant>>()
    }

    private class Fail(val status: Int, val code: String, message: String) : Exception(message)

    init {
        server.executor = Executors.newCachedThreadPool { Thread(it, "relay").apply { isDaemon = true } }
        server.createContext("/") { handle(it) }
    }

    fun start(): RelayServer = apply { server.start() }
    fun stop() = server.stop(0)

    private fun handle(ex: HttpExchange) {
        try {
            val parts = ex.requestURI.path.trim('/').split('/')
            val m = ex.requestMethod
            when {
                m == "POST" && parts == listOf("v1", "mailboxes") -> create(ex)
                parts.size >= 3 && parts[0] == "v1" && parts[1] == "mailboxes" -> {
                    val id = parts[2]
                    when {
                        parts.size == 3 && m == "DELETE" -> deleteMailbox(ex, id)
                        parts.size == 4 && parts[3] == "claim" && m == "POST" -> claim(ex, id)
                        parts.size == 4 && parts[3] == "push" && m == "PUT" -> push(ex, id)
                        parts.size == 4 && parts[3] in listOf(TO_APP, TO_CLIENT) -> when (m) {
                            "POST" -> post(ex, id, parts[3])
                            "GET" -> read(ex, id, parts[3])
                            "DELETE" -> ack(ex, id, parts[3])
                            else -> throw Fail(405, "method_not_allowed", m)
                        }
                        else -> throw Fail(404, "not_found", "no route")
                    }
                }
                else -> throw Fail(404, "not_found", "no route")
            }
        } catch (e: Fail) {
            json(ex, e.status, buildJsonObject { put("error", buildJsonObject { put("code", e.code); put("message", e.message ?: "") }) })
        } catch (e: kotlinx.serialization.SerializationException) {
            json(ex, 400, buildJsonObject { put("error", buildJsonObject { put("code", "invalid_request"); put("message", "invalid JSON") }) })
        } catch (e: IllegalArgumentException) {
            json(ex, 400, buildJsonObject { put("error", buildJsonObject { put("code", "invalid_request"); put("message", e.message ?: "") }) })
        } catch (e: java.io.IOException) {
            // client went away
        } finally {
            ex.close()
        }
    }

    private fun create(ex: HttpExchange) {
        val pairingHash = body(ex)["pairing_hash"]?.jsonPrimitive?.content
        require(!pairingHash.isNullOrBlank() && pairingHash.length <= 64) { "pairing_hash is required" }
        val token = secret()
        val box = synchronized(lock) {
            prune()
            if (mailboxes.size >= MAX_MAILBOXES) throw Fail(429, "too_many_mailboxes", "relay is full")
            Mailbox(secret(16), pairingHash, clock().plus(PAIRING_TTL), hash(token)).also { mailboxes[it.id] = it }
        }
        json(ex, 201, buildJsonObject {
            put("mailbox", box.id); put("app_token", token); put("pairing_expires_at", box.pairingExpires.toString())
        })
    }

    private fun claim(ex: HttpExchange, id: String) {
        val pairing = body(ex)["pairing"]?.jsonPrimitive?.content ?: throw Fail(400, "invalid_request", "pairing is required")
        val token = secret()
        synchronized(lock) {
            val box = mailboxes[id] ?: throw Fail(404, "not_found", "unknown mailbox")
            if (box.clientToken != null || clock().isAfter(box.pairingExpires)) throw Fail(410, "pairing_used", "pairing code used or expired")
            val given = Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(pairing.toByteArray()))
            if (!MessageDigest.isEqual(given.toByteArray(), box.pairingHash.toByteArray())) throw Fail(403, "wrong_pairing", "wrong pairing code")
            box.clientToken = hash(token)
        }
        json(ex, 201, buildJsonObject { put("client_token", token) })
    }

    /** The app writes to-client and reads to-app; the client the other way. */
    private fun authorize(ex: HttpExchange, box: Mailbox, direction: String, writing: Boolean) {
        val token = bearer(ex) ?: throw Fail(401, "unauthenticated", "token required")
        val isApp = MessageDigest.isEqual(hash(token).toByteArray(), box.appToken.toByteArray())
        val isClient = box.clientToken?.let { MessageDigest.isEqual(hash(token).toByteArray(), it.toByteArray()) } == true
        if (!isApp && !isClient) throw Fail(401, "unauthenticated", "unknown token")
        val appSide = (direction == TO_CLIENT) == writing
        if (appSide != isApp) throw Fail(403, "forbidden", "wrong side for $direction")
    }

    private fun post(ex: HttpExchange, id: String, direction: String) {
        val data = body(ex)["data"]?.jsonPrimitive?.content ?: throw Fail(400, "invalid_request", "data is required")
        if (data.length > MAX_MESSAGE) throw Fail(413, "too_large", "message too large")
        var wake: String? = null
        val seq = synchronized(lock) {
            val box = mailboxes[id] ?: throw Fail(404, "not_found", "unknown mailbox")
            authorize(ex, box, direction, writing = true)
            val q = box.queues.getValue(direction)
            if (q.messages.size >= MAX_PENDING) throw Fail(429, "mailbox_full", "too many unread messages")
            val seq = q.nextSeq++
            q.messages.addLast(Triple(seq, data, clock()))
            if (direction == TO_APP && box.pushEndpoint != null && Duration.between(box.lastPush, clock()) >= PUSH_INTERVAL) {
                box.lastPush = clock(); wake = box.pushEndpoint
            }
            lock.notifyAll()
            seq
        }
        wake?.let { endpoint -> pushPool.execute { wakeUp(endpoint) } }
        json(ex, 201, buildJsonObject { put("seq", seq) })
    }

    private fun read(ex: HttpExchange, id: String, direction: String) {
        val q = query(ex)
        val after = q["after"]?.toLongOrNull() ?: 0
        val wait = (q["wait"]?.toIntOrNull() ?: 0).coerceIn(0, 25)
        val deadline = System.currentTimeMillis() + wait * 1000L
        val page = synchronized(lock) {
            var result: Pair<List<Triple<Long, String, Instant>>, Long>? = null
            while (result == null) {
                val box = mailboxes[id] ?: throw Fail(404, "not_found", "unknown mailbox")
                authorize(ex, box, direction, writing = false)
                val d = box.queues.getValue(direction)
                val msgs = d.messages.filter { it.first > after }.take(PAGE)
                val left = deadline - System.currentTimeMillis()
                if (msgs.isNotEmpty() || left <= 0) result = msgs to (d.nextSeq - 1) else lock.wait(left)
            }
            result
        }
        json(ex, 200, buildJsonObject {
            put("messages", buildJsonArray { page.first.forEach { add(buildJsonObject { put("seq", it.first); put("data", it.second) }) } })
            put("last", page.second)
        })
    }

    private fun ack(ex: HttpExchange, id: String, direction: String) {
        val through = query(ex)["through"]?.toLongOrNull() ?: throw Fail(400, "invalid_request", "through is required")
        synchronized(lock) {
            val box = mailboxes[id] ?: throw Fail(404, "not_found", "unknown mailbox")
            authorize(ex, box, direction, writing = false)
            box.queues.getValue(direction).messages.removeAll { it.first <= through }
        }
        ex.sendResponseHeaders(204, -1)
    }

    private fun push(ex: HttpExchange, id: String) {
        val endpoint = body(ex)["endpoint"]?.jsonPrimitive?.content ?: throw Fail(400, "invalid_request", "endpoint is required")
        val uri = runCatching { URI(endpoint) }.getOrNull()
        if (uri?.scheme != "https" && !(uri?.scheme == "http" && uri.host in setOf("127.0.0.1", "localhost"))) {
            throw Fail(422, "invalid_value", "endpoint must be https")
        }
        synchronized(lock) {
            val box = mailboxes[id] ?: throw Fail(404, "not_found", "unknown mailbox")
            authorize(ex, box, TO_APP, writing = false)
            box.pushEndpoint = endpoint
        }
        ex.sendResponseHeaders(204, -1)
    }

    private fun deleteMailbox(ex: HttpExchange, id: String) {
        synchronized(lock) {
            val box = mailboxes[id] ?: throw Fail(404, "not_found", "unknown mailbox")
            val token = bearer(ex) ?: throw Fail(401, "unauthenticated", "token required")
            val h = hash(token)
            if (h != box.appToken && h != box.clientToken) throw Fail(401, "unauthenticated", "unknown token")
            mailboxes.remove(id)
            lock.notifyAll()
        }
        ex.sendResponseHeaders(204, -1)
    }

    private fun wakeUp(endpoint: String) {
        synchronized(pushes) { pushes += endpoint }
        runCatching {
            val c = URI(endpoint).toURL().openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 5000; c.readTimeout = 5000
            c.setRequestProperty("TTL", "86400")
            c.outputStream.use { }
            c.responseCode
            c.disconnect()
        }
    }

    /** Drops unclaimed mailboxes a day after their pairing expired, and messages kept too long. */
    private fun prune() {
        val now = clock()
        mailboxes.values.removeIf { it.clientToken == null && now.isAfter(it.pairingExpires.plus(Duration.ofDays(1))) }
        mailboxes.values.forEach { box -> box.queues.values.forEach { d -> d.messages.removeIf { now.isAfter(it.third.plus(RETENTION)) } } }
    }

    private fun body(ex: HttpExchange): JsonObject {
        val text = ex.requestBody.readNBytes(MAX_MESSAGE + 1024).decodeToString()
        return Json.parseToJsonElement(text.ifBlank { "{}" }).jsonObject
    }

    private fun query(ex: HttpExchange): Map<String, String> =
        (ex.requestURI.rawQuery ?: "").split('&').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }

    private fun bearer(ex: HttpExchange): String? =
        ex.requestHeaders.getFirst("Authorization")?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")?.trim()

    private fun json(ex: HttpExchange, status: Int, body: JsonObject) {
        val bytes = body.toString().toByteArray()
        ex.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun secret(n: Int = 32) = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(n).also { random.nextBytes(it) })
    private fun hash(token: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(token.toByteArray()))
    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

    companion object {
        const val TO_APP = "to-app"
        const val TO_CLIENT = "to-client"
        const val MAX_MESSAGE = 64 * 1024
        const val MAX_PENDING = 2000
        const val MAX_MAILBOXES = 10_000
        const val PAGE = 200
        val PAIRING_TTL: Duration = Duration.ofMinutes(10)
        val RETENTION: Duration = Duration.ofDays(14)
        val PUSH_INTERVAL: Duration = Duration.ofSeconds(30)
    }
}
