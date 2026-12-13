package deciqueue.v1

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.time.Instant
import java.util.UUID

val V1Json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

/** Contract §3. */
@Serializable
data class Envelope(
    val v: Int = 1,
    val id: String = UUID.randomUUID().toString(),
    val type: String,
    val at: String = Instant.now().toString(),
    val body: JsonElement,
) {
    fun <T> bodyAs(serializer: KSerializer<T>): T = V1Json.decodeFromJsonElement(serializer, body)

    companion object {
        fun <T> of(type: String, serializer: KSerializer<T>, body: T) =
            Envelope(type = type, body = V1Json.encodeToJsonElement(serializer, body))
    }
}

object Type {
    const val HELLO = "hello"
    const val CARD = "card"
    const val CARD_GONE = "card_gone"
    const val QUEUE = "queue"
    const val RESULT = "result"
    const val GOODBYE = "goodbye"
    const val ACTION = "action"
}

object Actions {
    const val ANSWER = "answer"
    const val COMPLEMENT = "complement"
    const val REQUEST_CONTEXT = "request_context"
    const val SNOOZE = "snooze"
    const val SKIP = "skip"
    const val MARK = "mark"
    const val OPEN = "open"
    const val OPEN_LINK = "open_link"
    const val PRESENTED = "presented"
    const val DECLINE = "decline"
    val optional = listOf(COMPLEMENT, REQUEST_CONTEXT, SNOOZE, SKIP, MARK, OPEN, OPEN_LINK, PRESENTED, DECLINE)
}

object Kinds {
    const val CHOICE = "choice"
    const val YES_NO = "yes_no"
    const val OPEN = "open"
    const val READ = "read"
}

object States {
    const val OPEN = "open"
    const val ON_DESK = "on_desk"
    const val SNOOZED = "snoozed"
    const val AWAITING_CONTEXT = "awaiting_context"
    const val ANSWERED = "answered"
    const val CANCELLED = "cancelled"
    const val DECLINED = "declined"
}

@Serializable
data class Hello(val name: String, val contract: Int = 1, val actions: List<String> = emptyList())

@Serializable
data class CardOption(
    val id: String,
    val label: String,
    val consequence: String? = null,
    val recommended: Boolean = false,
)

@Serializable
data class CardLink(
    val url: String,
    val label: String? = null,
    @SerialName("read_minutes") val readMinutes: Int? = null,
    val protected: Boolean = false,
)

@Serializable
data class ContextRequest(
    val text: String,
    val at: String? = null,
    val state: String = "sent",
    val reply: String? = null,
)

@Serializable
data class CardAnswer(
    @SerialName("option_id") val optionId: String? = null,
    @SerialName("option_label") val optionLabel: String? = null,
    val text: String? = null,
    @SerialName("from_audio") val fromAudio: Boolean = false,
    val channel: String? = null,
    val at: String? = null,
)

/** Contract §4.2. */
@Serializable
data class Card(
    val id: String,
    val ref: String,
    val owner: String? = null,
    val front: String? = null,
    val question: String,
    val context: String? = null,
    val kind: String,
    val options: List<CardOption> = emptyList(),
    val link: CardLink? = null,
    val urgency: String = "whenever",
    val effort: String = "quick",
    @SerialName("due_at") val dueAt: String? = null,
    val overdue: Boolean = false,
    val blocks: String? = null,
    val authorizes: String? = null,
    val important: Boolean = false,
    val skipped: Boolean = false,
    /** The person may answer with free text instead of an option (§4.2); false only for a strict choice. */
    @SerialName("custom_answer") val customAnswer: Boolean = true,
    val status: String,
    @SerialName("snoozed_until") val snoozedUntil: String? = null,
    @SerialName("can_request_context") val canRequestContext: Boolean = true,
    @SerialName("context_request") val contextRequest: ContextRequest? = null,
    @SerialName("complement_until") val complementUntil: String? = null,
    val answers: List<CardAnswer> = emptyList(),
    val origin: CardOrigin? = null,
    val version: Long,
) {
    val finished: Boolean get() = status == States.ANSWERED || status == States.CANCELLED || status == States.DECLINED

    /** Whether the card has a free-text answer field: always on `open`, otherwise unless the client forbids it. */
    val takesText: Boolean get() = kind == Kinds.OPEN || customAnswer
}

/** Where a card comes from (§4.2), filled by the client from its own records. */
@Serializable
data class CardOrigin(
    val kind: String = "",
    val agent: String? = null,
    val system: String? = null,
    val project: String? = null,
    val session: String? = null,
    val task: String? = null,
    val artifact: String? = null,
    val label: String? = null,
    val url: String? = null,
)

@Serializable
data class CardGone(val id: String, val reason: String? = null)

@Serializable
data class QueueDeck(val id: String, val label: String, val count: Int = 0, val flow: Boolean = true)

/** Contract §4.4. */
@Serializable
data class Queue(
    val order: List<String> = emptyList(),
    @SerialName("on_desk") val onDesk: String? = null,
    val decks: List<QueueDeck> = emptyList(),
    val counts: Map<String, Int> = emptyMap(),
)

@Serializable
data class ResultError(val code: String, val message: String = "")

/** Contract §4.5. */
@Serializable
data class Result(
    @SerialName("op_id") val opId: String,
    val ok: Boolean,
    val card: Card? = null,
    val url: String? = null,
    val error: ResultError? = null,
)

@Serializable
data class Goodbye(val reason: String? = null)

/** Contract §5. */
@Serializable
data class Action(
    @SerialName("op_id") val opId: String = UUID.randomUUID().toString(),
    @SerialName("card_id") val cardId: String? = null,
    val action: String,
    val version: Long? = null,
    @SerialName("option_id") val optionId: String? = null,
    val text: String? = null,
    @SerialName("from_audio") val fromAudio: Boolean? = null,
    val minutes: Int? = null,
    val deck: String? = null,
    val important: Boolean? = null,
)
