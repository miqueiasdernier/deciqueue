package deciqueue.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** JSON settings shared by client, fake source and tests (spec §1: ignore unknown fields). */
val DqJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

const val PROTOCOL = "dq/1"

@Serializable
data class Discovery(
    val protocol: String,
    val name: String,
    val base: String,
    val capabilities: List<String> = emptyList(),
    val pairing: List<String> = listOf("link"),
)

@Serializable
data class PairRequest(
    val code: String,
    @SerialName("device_name") val deviceName: String,
    val platform: String = "android",
)

@Serializable
data class SourceInfo(val name: String)

@Serializable
data class PairStartRequest(
    @SerialName("device_name") val deviceName: String,
    val platform: String = "android",
)

/** A pairing request waiting for the owner to type [userCode] in the source (spec §3.1). */
@Serializable
data class PairStart(
    @SerialName("device_code") val deviceCode: String,
    @SerialName("user_code") val userCode: String,
    @SerialName("expires_at") val expiresAt: String,
    val interval: Int = 3,
)

@Serializable
data class PairPollRequest(@SerialName("device_code") val deviceCode: String)

/** Outcome of one poll of a pairing request. */
sealed interface PairPoll {
    data object Pending : PairPoll
    data class Paired(val response: PairResponse) : PairPoll
}

@Serializable
data class PairResponse(
    @SerialName("device_id") val deviceId: String,
    val credential: String,
    val scopes: List<String> = emptyList(),
    val source: SourceInfo,
)

@Serializable
data class Option(val id: String, val label: String, val recommended: Boolean = false)

@Serializable
data class Owner(val label: String)

@Serializable
data class CardLink(val url: String, val label: String? = null, val ticket: Boolean = false)

@Serializable
data class Answer(
    @SerialName("option_id") val optionId: String? = null,
    @SerialName("option_label") val optionLabel: String? = null,
    val text: String? = null,
    @SerialName("from_audio") val fromAudio: Boolean = false,
    val channel: String? = null,
    val at: String? = null,
)

@Serializable
data class Card(
    val id: String,
    val ref: String,
    val question: String,
    val context: String? = null,
    val kind: String,
    val options: List<Option> = emptyList(),
    val urgency: String = "whenever",
    val effort: String = "quick",
    @SerialName("due_at") val dueAt: String? = null,
    val owner: Owner? = null,
    val status: String,
    val version: Long,
    val important: Boolean = false,
    val link: CardLink? = null,
    val url: String? = null,
    val answer: Answer? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
) {
    /** Spec §4: only open and snoozed cards accept actions. */
    val actionable: Boolean get() = status == Status.OPEN || status == Status.SNOOZED
    val finished: Boolean get() = status == Status.ANSWERED || status == Status.CANCELLED
}

object Status {
    const val OPEN = "open"
    const val AWAITING_CONTEXT = "awaiting_context"
    const val SNOOZED = "snoozed"
    const val ANSWERED = "answered"
    const val CANCELLED = "cancelled"
}

object Kind {
    const val CHOICE = "choice"
    const val YES_NO = "yes_no"
    const val OPEN = "open"
    const val READ = "read"
}

@Serializable
data class Deck(val id: String, val label: String, val count: Int = 0)

@Serializable
data class CardPage(
    val cards: List<Card> = emptyList(),
    val decks: List<Deck> = emptyList(),
    val cursor: String? = null,
)

@Serializable
data class ErrorBody(val error: ErrorDetail)

@Serializable
data class ErrorDetail(val code: String, val message: String = "")

/** Body of every card action (spec §6). Unused fields stay null and are not sent. */
@Serializable
data class ActionBody(
    @SerialName("op_id") val opId: String,
    @SerialName("expected_version") val expectedVersion: Long? = null,
    @SerialName("option_id") val optionId: String? = null,
    val text: String? = null,
    @SerialName("from_audio") val fromAudio: Boolean? = null,
    val minutes: Int? = null,
    val important: Boolean? = null,
)

object Action {
    const val ANSWER = "answer"
    const val COMPLEMENT = "complement"
    const val REQUEST_CONTEXT = "request-context"
    const val SKIP = "skip"
    const val SNOOZE = "snooze"
    const val MARK = "mark"
    const val PRESENTED = "presented"
    val all = setOf(ANSWER, COMPLEMENT, REQUEST_CONTEXT, SKIP, SNOOZE, MARK, PRESENTED)
}
