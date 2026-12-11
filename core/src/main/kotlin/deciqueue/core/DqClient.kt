package deciqueue.core

import kotlinx.serialization.encodeToString
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A protocol error answered by the source (spec §1). */
class DqException(val status: Int, val code: String, message: String) :
    IOException("$status $code: $message") {
    /** The source will never accept this request as sent: drop it, do not retry. */
    val permanent: Boolean get() = status in 400..499 && status != 408 && status != 429
}

/**
 * Client of one dq/1 source. Stateless apart from the credential; the caller
 * keeps cursors and the outbox. All calls block: run them off the main thread.
 */
class DqClient(
    base: String,
    private val credential: String? = null,
    private val http: OkHttpClient = defaultHttp(),
) {
    val base: String = base.trimEnd('/')

    fun withCredential(credential: String) = DqClient(base, credential, http)

    fun pair(code: String, deviceName: String): PairResponse =
        post("pair", DqJson.encodeToString(PairRequest(code, deviceName)), auth = false)
            .let { DqJson.decodeFromString(it) }

    /** Starts a pairing request whose code the owner types in the source (spec §3.1). */
    fun pairStart(deviceName: String): PairStart =
        post("pair/start", DqJson.encodeToString(PairStartRequest(deviceName)), auth = false)
            .let { DqJson.decodeFromString(it) }

    /**
     * Polls a pairing request. Throws [DqException] with 410 when it expired or
     * was already delivered, 404 when the source does not know it.
     */
    fun pairPoll(deviceCode: String): PairPoll {
        val req = request("$base/pair/poll", auth = false)
            .post(DqJson.encodeToString(PairPollRequest(deviceCode)).toRequestBody(JSON)).build()
        return http.newCall(req).execute().use { res ->
            val text = res.bodyOrThrow()
            if (res.code == 202) PairPoll.Pending else PairPoll.Paired(DqJson.decodeFromString(text))
        }
    }

    fun cards(since: String? = null, deck: String? = null): CardPage {
        val url = "$base/cards".toHttpUrl().newBuilder().apply {
            if (since != null) addQueryParameter("since", since)
            if (deck != null) addQueryParameter("deck", deck)
        }.build()
        return DqJson.decodeFromString(execute(request(url.toString()).get().build()))
    }

    fun card(id: String): Card = DqJson.decodeFromString(execute(request("$base/cards/${enc(id)}").get().build()))

    fun act(cardId: String, action: String, body: ActionBody): Card {
        require(action in Action.all) { "unknown action $action" }
        return DqJson.decodeFromString(post("cards/${enc(cardId)}/$action", DqJson.encodeToString(body)))
    }

    fun unpair() {
        execute(request("$base/device").delete().build())
    }

    private fun post(path: String, json: String, auth: Boolean = true): String =
        execute(request("$base/$path", auth).post(json.toRequestBody(JSON)).build())

    private fun request(url: String, auth: Boolean = true): Request.Builder =
        Request.Builder().url(url).header("Accept", "application/json").apply {
            if (auth) credential?.let { header("Authorization", "Bearer $it") }
        }

    private fun execute(req: Request): String = http.newCall(req).execute().use { it.bodyOrThrow() }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        fun defaultHttp(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

        /** Reads `/.well-known/decision-queue` from the origin of [url]. */
        fun discover(url: String, http: OkHttpClient = defaultHttp()): Discovery {
            val origin = url.toHttpUrl().newBuilder().encodedPath("/").query(null).build()
            val req = Request.Builder().url(origin.resolve(".well-known/decision-queue")!!).get().build()
            val d: Discovery = DqJson.decodeFromString(http.newCall(req).execute().use { it.bodyOrThrow() })
            val abs = origin.resolve(d.base)?.toString()?.trimEnd('/') ?: d.base
            return d.copy(base = abs)
        }

        private fun enc(s: String) = java.net.URLEncoder.encode(s, Charsets.UTF_8).replace("+", "%20")

        internal fun Response.bodyOrThrow(): String {
            val text = body?.string().orEmpty()
            if (isSuccessful) return text
            val err = runCatching { DqJson.decodeFromString<ErrorBody>(text).error }.getOrNull()
            throw DqException(code, err?.code ?: "http_$code", err?.message ?: text.take(200))
        }
    }
}
