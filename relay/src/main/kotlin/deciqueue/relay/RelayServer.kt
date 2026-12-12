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
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.Connection
import java.sql.DriverManager
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.Executors

/**
 * The DeciQueue relay (contract §6): mailboxes of encrypted messages between
 * the app and a client. It keeps them in SQLite ([database] is a file path,
 * or ":memory:" for tests), never sees a message key, and wakes the app by
 * posting a body-less request to its push endpoint.
 *
 * Behind a reverse proxy, set [trustedProxy] to the proxy's address so the
 * per-address limit on new mailboxes uses X-Forwarded-For. A non-empty
 * [allowFrom] drops connections from any other socket address.
 *
 * Only `/health`, mailbox creation and the claim (which needs the pairing
 * code) answer without a token; every other route answers 401 to a request
 * without one. Push endpoints must be https on a public address, so nobody
 * can make the relay call into its own network; [localPush] also accepts
 * http on loopback, for tests only.
 */
class RelayServer(
    port: Int = 0,
    host: String = "127.0.0.1",
    database: String = ":memory:",
    private val trustedProxy: String? = null,
    private val allowFrom: Set<String> = emptySet(),
    private val localPush: Boolean = false,
    private val clock: () -> Instant = Instant::now,
    /** Optional: turns the app's recordings into text (§ transcription). Without it the endpoint says 503. */
    private val transcriber: Transcriber? = null,
) {
    private val server = HttpServer.create(InetSocketAddress(host, port), 0)
    private val lock = Object()
    private val random = SecureRandom()
    private val db: Connection = DriverManager.getConnection("jdbc:sqlite:$database")
    private val pushPool = Executors.newSingleThreadExecutor { Thread(it, "relay-push").apply { isDaemon = true } }
    private val creations = mutableMapOf<String, ArrayDeque<Instant>>()
    private val transcriptions = mutableMapOf<String, ArrayDeque<Instant>>()

    /** Wake-ups posted to push endpoints, for tests. */
    val pushes = mutableListOf<String>()

    val port: Int get() = server.address.port
    val url: String get() = "http://127.0.0.1:$port"

    private class Fail(val status: Int, val code: String, message: String) : Exception(message)

    private data class Box(
        val id: String, val pairingHash: String, val pairingExpires: Long, val appToken: String,
        val clientToken: String?, val pushEndpoint: String?, val lastPush: Long, val created: Long,
    )

    init {
        db.createStatement().use { st ->
            st.execute("PRAGMA journal_mode=WAL")
            st.execute("PRAGMA busy_timeout=5000")
            st.execute("""CREATE TABLE IF NOT EXISTS mailboxes (
                id TEXT PRIMARY KEY, pairing_hash TEXT NOT NULL, pairing_expires INTEGER NOT NULL,
                app_token TEXT NOT NULL, client_token TEXT, push_endpoint TEXT, last_push INTEGER NOT NULL DEFAULT 0,
                next_to_app INTEGER NOT NULL DEFAULT 1, next_to_client INTEGER NOT NULL DEFAULT 1,
                created INTEGER NOT NULL)""")
            st.execute("""CREATE TABLE IF NOT EXISTS messages (
                mailbox TEXT NOT NULL, direction TEXT NOT NULL, seq INTEGER NOT NULL, data TEXT NOT NULL, at INTEGER NOT NULL,
                PRIMARY KEY (mailbox, direction, seq))""")
            st.execute("CREATE INDEX IF NOT EXISTS messages_at ON messages(at)")
        }
        server.executor = Executors.newCachedThreadPool { Thread(it, "relay").apply { isDaemon = true } }
        server.createContext("/") { handle(it) }
    }

    fun start(): RelayServer = apply { server.start() }
    fun stop() {
        server.stop(0)
        synchronized(lock) { db.close() }
    }

    private fun handle(ex: HttpExchange) {
        try {
            if (allowFrom.isNotEmpty() && ex.remoteAddress.address.hostAddress !in allowFrom) {
                throw Fail(403, "forbidden", "not accepted from this address")
            }
            val parts = ex.requestURI.path.trim('/').split('/')
            val m = ex.requestMethod
            when {
                m == "GET" && parts == listOf("health") -> json(ex, 200, buildJsonObject { put("ok", true) })
                m == "POST" && parts == listOf("v1", "mailboxes") -> create(ex)
                parts.size >= 3 && parts[0] == "v1" && parts[1] == "mailboxes" -> {
                    val id = parts[2]
                    // Every mailbox route but the claim needs a token, checked before anything else.
                    if (!(parts.size == 4 && parts[3] == "claim") && bearer(ex) == null) {
                        throw Fail(401, "unauthenticated", "token required")
                    }
                    when {
                        parts.size == 3 && m == "DELETE" -> deleteMailbox(ex, id)
                        parts.size == 4 && parts[3] == "claim" && m == "POST" -> claim(ex, id)
                        parts.size == 4 && parts[3] == "push" && m == "PUT" -> push(ex, id)
                        parts.size == 4 && parts[3] == "transcribe" && m == "POST" -> transcribe(ex, id)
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
            error(ex, e.status, e.code, e.message ?: "")
        } catch (e: kotlinx.serialization.SerializationException) {
            error(ex, 400, "invalid_request", "invalid JSON")
        } catch (e: IllegalArgumentException) {
            error(ex, 400, "invalid_request", e.message ?: "")
        } catch (e: java.io.IOException) {
            // client went away
        } catch (e: Exception) {
            runCatching { error(ex, 500, "internal", "internal error") }
        } finally {
            ex.close()
        }
    }

    private fun box(id: String): Box? = db.prepareStatement(
        "SELECT id, pairing_hash, pairing_expires, app_token, client_token, push_endpoint, last_push, created FROM mailboxes WHERE id = ?",
    ).use { st ->
        st.setString(1, id)
        st.executeQuery().use { rs ->
            if (!rs.next()) null else Box(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getLong(7), rs.getLong(8))
        }
    }

    private fun exec(sql: String, vararg args: Any?): Int = db.prepareStatement(sql).use { st ->
        args.forEachIndexed { i, a -> st.setObject(i + 1, a) }
        st.executeUpdate()
    }

    private fun create(ex: HttpExchange) {
        val pairingHash = body(ex)["pairing_hash"]?.jsonPrimitive?.content
        require(!pairingHash.isNullOrBlank() && pairingHash.length <= 64) { "pairing_hash is required" }
        val token = secret()
        val id = secret(16)
        val now = clock()
        synchronized(lock) {
            prune()
            limitCreation(ex, now)
            val count = db.createStatement().use { it.executeQuery("SELECT COUNT(*) FROM mailboxes").use { rs -> rs.next(); rs.getInt(1) } }
            if (count >= MAX_MAILBOXES) throw Fail(429, "too_many_mailboxes", "relay is full")
            exec("INSERT INTO mailboxes (id, pairing_hash, pairing_expires, app_token, created) VALUES (?, ?, ?, ?, ?)",
                id, pairingHash, now.plus(PAIRING_TTL).toEpochMilli(), hash(token), now.toEpochMilli())
        }
        json(ex, 201, buildJsonObject {
            put("mailbox", id); put("app_token", token); put("pairing_expires_at", now.plus(PAIRING_TTL).toString())
        })
    }

    /** At most [CREATE_PER_HOUR] new mailboxes per address per hour. */
    private fun limitCreation(ex: HttpExchange, now: Instant) {
        val peer = ex.remoteAddress.address.hostAddress
        // The last entry is the one the trusted proxy wrote; earlier ones come from the caller.
        val forwarded = ex.requestHeaders.getFirst("X-Forwarded-For")?.substringAfterLast(',')?.trim()
        val address = if (trustedProxy != null && peer == trustedProxy && !forwarded.isNullOrBlank()) forwarded else peer
        val recent = creations.getOrPut(address) { ArrayDeque() }
        while (recent.isNotEmpty() && recent.first().isBefore(now.minus(Duration.ofHours(1)))) recent.removeFirst()
        if (recent.size >= CREATE_PER_HOUR) throw Fail(429, "too_many_requests", "too many new connections; try again later")
        recent.addLast(now)
    }

    private fun claim(ex: HttpExchange, id: String) {
        val pairing = body(ex)["pairing"]?.jsonPrimitive?.content ?: throw Fail(400, "invalid_request", "pairing is required")
        val token = secret()
        synchronized(lock) {
            val box = box(id) ?: throw Fail(404, "not_found", "unknown mailbox")
            if (box.clientToken != null || clock().toEpochMilli() > box.pairingExpires) throw Fail(410, "pairing_used", "pairing code used or expired")
            val given = Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(pairing.toByteArray()))
            if (!MessageDigest.isEqual(given.toByteArray(), box.pairingHash.toByteArray())) throw Fail(403, "wrong_pairing", "wrong pairing code")
            exec("UPDATE mailboxes SET client_token = ? WHERE id = ? AND client_token IS NULL", hash(token), id)
        }
        json(ex, 201, buildJsonObject { put("client_token", token) })
    }

    /** The app writes to-client and reads to-app; the client the other way. */
    private fun authorize(ex: HttpExchange, box: Box, direction: String, writing: Boolean) {
        val token = bearer(ex) ?: throw Fail(401, "unauthenticated", "token required")
        val h = hash(token).toByteArray()
        val isApp = MessageDigest.isEqual(h, box.appToken.toByteArray())
        val isClient = box.clientToken?.let { MessageDigest.isEqual(h, it.toByteArray()) } == true
        if (!isApp && !isClient) throw Fail(401, "unauthenticated", "unknown token")
        val appSide = (direction == TO_CLIENT) == writing
        if (appSide != isApp) throw Fail(403, "forbidden", "wrong side for $direction")
    }

    private fun post(ex: HttpExchange, id: String, direction: String) {
        val data = body(ex)["data"]?.jsonPrimitive?.content ?: throw Fail(400, "invalid_request", "data is required")
        if (data.length > MAX_MESSAGE) throw Fail(413, "too_large", "message too large")
        var wake: String? = null
        val seq = synchronized(lock) {
            val box = box(id) ?: throw Fail(404, "not_found", "unknown mailbox")
            authorize(ex, box, direction, writing = true)
            val pending = db.prepareStatement("SELECT COUNT(*) FROM messages WHERE mailbox = ? AND direction = ?").use { st ->
                st.setString(1, id); st.setString(2, direction); st.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
            }
            if (pending >= MAX_PENDING) throw Fail(429, "mailbox_full", "too many unread messages")
            val column = if (direction == TO_APP) "next_to_app" else "next_to_client"
            val seq = db.prepareStatement("SELECT $column FROM mailboxes WHERE id = ?").use { st ->
                st.setString(1, id); st.executeQuery().use { rs -> rs.next(); rs.getLong(1) }
            }
            val now = clock().toEpochMilli()
            db.autoCommit = false
            try {
                exec("INSERT INTO messages (mailbox, direction, seq, data, at) VALUES (?, ?, ?, ?, ?)", id, direction, seq, data, now)
                exec("UPDATE mailboxes SET $column = ? WHERE id = ?", seq + 1, id)
                if (direction == TO_APP && box.pushEndpoint != null && now - box.lastPush >= PUSH_INTERVAL.toMillis()) {
                    exec("UPDATE mailboxes SET last_push = ? WHERE id = ?", now, id)
                    wake = box.pushEndpoint
                }
                db.commit()
            } catch (e: Exception) {
                db.rollback(); throw e
            } finally {
                db.autoCommit = true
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
            var result: Pair<List<Pair<Long, String>>, Long>? = null
            while (result == null) {
                val box = box(id) ?: throw Fail(404, "not_found", "unknown mailbox")
                authorize(ex, box, direction, writing = false)
                val msgs = db.prepareStatement("SELECT seq, data FROM messages WHERE mailbox = ? AND direction = ? AND seq > ? ORDER BY seq LIMIT $PAGE").use { st ->
                    st.setString(1, id); st.setString(2, direction); st.setLong(3, after)
                    st.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getLong(1) to rs.getString(2)) } }
                }
                val left = deadline - System.currentTimeMillis()
                if (msgs.isNotEmpty() || left <= 0) {
                    val column = if (direction == TO_APP) "next_to_app" else "next_to_client"
                    val last = db.prepareStatement("SELECT $column FROM mailboxes WHERE id = ?").use { st ->
                        st.setString(1, id); st.executeQuery().use { rs -> rs.next(); rs.getLong(1) - 1 }
                    }
                    result = msgs to last
                } else {
                    lock.wait(left)
                }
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
            val box = box(id) ?: throw Fail(404, "not_found", "unknown mailbox")
            authorize(ex, box, direction, writing = false)
            exec("DELETE FROM messages WHERE mailbox = ? AND direction = ? AND seq <= ?", id, direction, through)
        }
        ex.sendResponseHeaders(204, -1)
    }

    private fun push(ex: HttpExchange, id: String) {
        val endpoint = body(ex)["endpoint"]?.jsonPrimitive?.content ?: throw Fail(400, "invalid_request", "endpoint is required")
        if (endpoint.length > 2048 || !pushAllowed(endpoint)) {
            log("push endpoint refused for mailbox ${id.take(6)}: ${hostOf(endpoint)}")
            throw Fail(422, "invalid_value", "endpoint must be https on a public address")
        }
        synchronized(lock) {
            val box = box(id) ?: throw Fail(404, "not_found", "unknown mailbox")
            authorize(ex, box, TO_APP, writing = false)
            exec("UPDATE mailboxes SET push_endpoint = ? WHERE id = ?", endpoint, id)
        }
        log("push endpoint set for mailbox ${id.take(6)}: ${hostOf(endpoint)}")
        ex.sendResponseHeaders(204, -1)
    }

    /**
     * The app's recording in, its text out. Only the app side of a paired
     * mailbox may ask, at most [TRANSCRIBE_PER_HOUR] times an hour, for at
     * most [MAX_AUDIO] bytes (about two minutes of speech). The audio and the
     * text are kept nowhere and logged never; the log line has the size, the
     * status and the time it took.
     */
    private fun transcribe(ex: HttpExchange, id: String) {
        synchronized(lock) {
            val box = box(id) ?: throw Fail(404, "not_found", "unknown mailbox")
            val token = bearer(ex) ?: throw Fail(401, "unauthenticated", "token required")
            if (!MessageDigest.isEqual(hash(token).toByteArray(), box.appToken.toByteArray())) throw Fail(403, "forbidden", "only the app transcribes")
            if (box.clientToken == null) throw Fail(403, "forbidden", "mailbox not paired")
        }
        val service = transcriber ?: throw Fail(503, "transcription_unavailable", "this relay does not transcribe")
        val type = ex.requestHeaders.getFirst("Content-Type")?.takeIf { it.startsWith("audio/") }
            ?: throw Fail(415, "unsupported_media_type", "send the recording as audio/*")
        val audio = ex.requestBody.readNBytes(MAX_AUDIO + 1)
        if (audio.size > MAX_AUDIO) throw Fail(413, "too_large", "recording too long")
        if (audio.isEmpty()) throw Fail(400, "invalid_request", "empty recording")
        val now = clock()
        synchronized(transcriptions) {
            val recent = transcriptions.getOrPut(id) { ArrayDeque() }
            while (recent.isNotEmpty() && recent.first().isBefore(now.minus(Duration.ofHours(1)))) recent.removeFirst()
            if (recent.size >= TRANSCRIBE_PER_HOUR) throw Fail(429, "too_many_transcriptions", "try again later")
            recent.addLast(now)
        }
        val started = System.nanoTime()
        val text = try {
            service.transcribe(audio, type)
        } catch (e: Exception) {
            log("transcription for mailbox ${id.take(6)}: ${audio.size / 1024} KB failed (${e.javaClass.simpleName}) in ${(System.nanoTime() - started) / 1_000_000} ms")
            throw Fail(502, "transcription_failed", "the transcription service failed")
        }
        log("transcription for mailbox ${id.take(6)}: ${audio.size / 1024} KB, ok in ${(System.nanoTime() - started) / 1_000_000} ms")
        json(ex, 200, buildJsonObject { put("text", text) })
    }

    private fun deleteMailbox(ex: HttpExchange, id: String) {
        synchronized(lock) {
            val box = box(id) ?: throw Fail(404, "not_found", "unknown mailbox")
            val token = bearer(ex) ?: throw Fail(401, "unauthenticated", "token required")
            val h = hash(token)
            if (h != box.appToken && h != box.clientToken) throw Fail(401, "unauthenticated", "unknown token")
            exec("DELETE FROM messages WHERE mailbox = ?", id)
            exec("DELETE FROM mailboxes WHERE id = ?", id)
            lock.notifyAll()
        }
        ex.sendResponseHeaders(204, -1)
    }

    /**
     * https with a host that resolves only to public addresses (checked again
     * at each wake-up, since DNS can change); http on loopback only with [localPush].
     */
    private fun pushAllowed(endpoint: String): Boolean {
        val uri = runCatching { URI(endpoint) }.getOrNull() ?: return false
        val host = uri.host ?: return false
        if (uri.rawUserInfo != null) return false
        if (localPush && uri.scheme == "http" && host in setOf("127.0.0.1", "localhost")) return true
        if (uri.scheme != "https") return false
        val addresses = runCatching { InetAddress.getAllByName(host) }.getOrNull() ?: return false
        return addresses.isNotEmpty() && addresses.none { private(it) }
    }

    private fun private(a: InetAddress): Boolean {
        if (a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || a.isAnyLocalAddress || a.isMulticastAddress) return true
        val b = a.address
        return when (b.size) {
            4 -> (b[0].toInt() and 0xff) == 100 && (b[1].toInt() and 0xc0) == 64 || // 100.64/10, shared address space
                (b[0].toInt() and 0xff) == 0 // 0/8
            else -> (b[0].toInt() and 0xfe) == 0xfc // fc00::/7, unique local
        }
    }

    private fun wakeUp(endpoint: String) {
        synchronized(pushes) { pushes += endpoint }
        if (!pushAllowed(endpoint)) {
            log("wake-up skipped, ${hostOf(endpoint)} is no longer public")
            return
        }
        runCatching {
            val c = URI(endpoint).toURL().openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 5000; c.readTimeout = 5000
            c.setRequestProperty("TTL", "86400")
            c.outputStream.use { }
            val code = c.responseCode
            c.disconnect()
            code
        }.onSuccess { log("wake-up to ${hostOf(endpoint)}: HTTP $it") }
            .onFailure { log("wake-up to ${hostOf(endpoint)} failed: ${it.javaClass.simpleName}") }
    }

    /**
     * One line per push event, for diagnosing a notification that did not
     * come: the mailbox id's first characters and the push host only, never
     * the endpoint path (it is the distributor's secret) nor any content.
     */
    private fun log(line: String) = System.err.println(line)

    private fun hostOf(endpoint: String) = runCatching { URI(endpoint).host }.getOrNull() ?: "?"

    /** Drops unclaimed mailboxes a day after their pairing expired, and messages kept too long. */
    private fun prune() {
        val now = clock()
        exec("DELETE FROM messages WHERE at < ?", now.minus(RETENTION).toEpochMilli())
        exec("DELETE FROM mailboxes WHERE client_token IS NULL AND pairing_expires < ?", now.minus(Duration.ofDays(1)).toEpochMilli())
    }

    private fun body(ex: HttpExchange): JsonObject {
        val text = ex.requestBody.readNBytes(MAX_MESSAGE + 1024).decodeToString()
        return Json.parseToJsonElement(text.ifBlank { "{}" }).jsonObject
    }

    private fun query(ex: HttpExchange): Map<String, String> =
        (ex.requestURI.rawQuery ?: "").split('&').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }

    private fun bearer(ex: HttpExchange): String? =
        ex.requestHeaders.getFirst("Authorization")?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")?.trim()

    private fun error(ex: HttpExchange, status: Int, code: String, message: String) =
        json(ex, status, buildJsonObject { put("error", buildJsonObject { put("code", code); put("message", message) }) })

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
        /** About two minutes of speech in AAC at 64 kbit/s. */
        const val MAX_AUDIO = 1536 * 1024
        const val TRANSCRIBE_PER_HOUR = 60
        const val MAX_PENDING = 2000
        const val MAX_MAILBOXES = 10_000
        const val CREATE_PER_HOUR = 30
        const val PAGE = 200
        val PAIRING_TTL: Duration = Duration.ofMinutes(10)
        val RETENTION: Duration = Duration.ofDays(14)
        val PUSH_INTERVAL: Duration = Duration.ofSeconds(30)
    }
}
