package deciqueue.v1

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.encodeToString
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** An error answered by the relay (contract §6). */
class RelayException(val status: Int, val code: String, message: String) : IOException("$status $code: $message") {
    /** The relay will never accept this request as sent. */
    val permanent: Boolean get() = status in 400..499 && status != 408 && status != 429
}

@Serializable data class CreateRequest(@SerialName("pairing_hash") val pairingHash: String)
@Serializable data class Created(val mailbox: String, @SerialName("app_token") val appToken: String, @SerialName("pairing_expires_at") val pairingExpiresAt: String? = null)
@Serializable data class ClaimRequest(val pairing: String)
@Serializable data class Claimed(@SerialName("client_token") val clientToken: String)
@Serializable data class SendRequest(val data: String)
@Serializable data class Sent(val seq: Long)
@Serializable data class Stored(val seq: Long, val data: String)
@Serializable data class Page(val messages: List<Stored> = emptyList(), val last: Long = 0)
@Serializable data class PushRequest(val endpoint: String)
@Serializable data class Transcription(val text: String)
@Serializable private data class ErrBody(val error: ErrDetail)
@Serializable private data class ErrDetail(val code: String, val message: String = "")

/** HTTP client of a relay (contract §6). Calls block. */
class RelayClient(val relay: String, private val http: OkHttpClient = defaultHttp()) {
    private val base = relay.trimEnd('/')

    fun create(pairingHash: String): Created =
        call("POST", "/v1/mailboxes", null, V1Json.encodeToString(CreateRequest(pairingHash)))

    fun claim(mailbox: String, pairing: String): Claimed =
        call("POST", "/v1/mailboxes/$mailbox/claim", null, V1Json.encodeToString(ClaimRequest(pairing)))

    fun send(mailbox: String, direction: String, token: String, data: String): Sent =
        call("POST", "/v1/mailboxes/$mailbox/$direction", token, V1Json.encodeToString(SendRequest(data)))

    fun read(mailbox: String, direction: String, token: String, after: Long, waitSeconds: Int = 0): Page =
        call("GET", "/v1/mailboxes/$mailbox/$direction?after=$after&wait=$waitSeconds", token, null)

    fun ack(mailbox: String, direction: String, token: String, through: Long) {
        call<Unit?>("DELETE", "/v1/mailboxes/$mailbox/$direction?through=$through", token, null)
    }

    fun setPush(mailbox: String, token: String, endpoint: String) {
        call<Unit?>("PUT", "/v1/mailboxes/$mailbox/push", token, V1Json.encodeToString(PushRequest(endpoint)))
    }

    /**
     * The relay's text for a recording the app made (the app side only). The
     * audio goes in the clear to the relay and its transcription service, and
     * nowhere else; what the app then sends with the text is sealed as always.
     */
    fun transcribe(mailbox: String, token: String, audio: ByteArray, contentType: String): String {
        val req = Request.Builder().url((base + "/v1/mailboxes/$mailbox/transcribe").toHttpUrl())
            .post(audio.toRequestBody(contentType.toMediaType()))
            .header("Accept", "application/json").header("Authorization", "Bearer $token")
            .build()
        http.newBuilder().readTimeout(90, TimeUnit.SECONDS).build().newCall(req).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val err = runCatching { V1Json.decodeFromString<ErrBody>(text).error }.getOrNull()
                throw RelayException(res.code, err?.code ?: "http_${res.code}", err?.message ?: text.take(200))
            }
            return V1Json.decodeFromString<Transcription>(text).text
        }
    }

    fun delete(mailbox: String, token: String) {
        call<Unit?>("DELETE", "/v1/mailboxes/$mailbox", token, null)
    }

    private inline fun <reified T> call(method: String, path: String, token: String?, json: String?): T {
        val body = json?.toRequestBody(JSON)
        val req = Request.Builder().url((base + path).toHttpUrl()).method(method, body ?: if (method == "POST" || method == "PUT") "".toRequestBody(JSON) else null)
            .header("Accept", "application/json")
            .apply { if (token != null) header("Authorization", "Bearer $token") }
            .build()
        http.newCall(req).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val err = runCatching { V1Json.decodeFromString<ErrBody>(text).error }.getOrNull()
                throw RelayException(res.code, err?.code ?: "http_${res.code}", err?.message ?: text.take(200))
            }
            if (T::class == Unit::class || text.isBlank()) @Suppress("UNCHECKED_CAST") return null as T
            return V1Json.decodeFromString(text)
        }
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        fun defaultHttp(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build()
    }
}

/**
 * One side of a mailbox: seals what it sends, opens what it reads, and drops
 * what does not decrypt. [reads] is the direction this side reads.
 */
class MailboxSide(
    val relay: RelayClient,
    val mailbox: String,
    private val key: ByteArray,
    val token: String,
    val reads: String,
) {
    val writes: String get() = if (reads == Seal.TO_APP) Seal.TO_CLIENT else Seal.TO_APP

    fun send(envelope: Envelope): Long =
        relay.send(mailbox, writes, token, Seal.seal(key, mailbox, writes, V1Json.encodeToString(envelope))).seq

    /** Messages after [after], decrypted, with the last sequence number seen. */
    fun receive(after: Long, waitSeconds: Int = 0): Pair<List<Envelope>, Long> {
        val page = relay.read(mailbox, reads, token, after, waitSeconds)
        val envelopes = page.messages.mapNotNull { m ->
            Seal.open(key, mailbox, reads, m.data)?.let { runCatching { V1Json.decodeFromString<Envelope>(it) }.getOrNull() }
        }
        return envelopes to maxOf(after, page.messages.maxOfOrNull { it.seq } ?: after)
    }

    fun ack(through: Long) = relay.ack(mailbox, reads, token, through)
}
