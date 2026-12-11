package deciqueue.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.IOException
import java.util.UUID

/** An action waiting to reach its source. The op_id is fixed when queued (spec §6). */
@Serializable
data class PendingOp(
    val sourceId: String,
    val cardId: String,
    val action: String,
    val body: ActionBody,
    val attempts: Int = 0,
    val lastError: String? = null,
)

/** Where the outbox is kept. The app stores it in a private file; tests in memory. */
interface OutboxStore {
    fun load(): String?
    fun save(json: String)
}

class MemoryOutboxStore : OutboxStore {
    private var value: String? = null
    override fun load() = value
    override fun save(json: String) { value = json }
}

/** Outcome of one flush for one operation. */
sealed interface FlushResult {
    val op: PendingOp
    data class Sent(override val op: PendingOp, val card: Card) : FlushResult
    /** The source refused it for good (conflict, already answered…): it was dropped. */
    data class Rejected(override val op: PendingOp, val error: DqException) : FlushResult
    /** Network or server trouble: it stays queued. */
    data class Deferred(override val op: PendingOp, val error: IOException) : FlushResult
}

/**
 * Offline outbox. Every action is queued first and then sent, in order, per
 * source. Retrying is safe because the op_id makes the source apply it once.
 */
class Outbox(private val store: OutboxStore) {
    private val ops = mutableListOf<PendingOp>()

    init {
        store.load()?.let { ops += DqJson.decodeFromString<List<PendingOp>>(it) }
    }

    @Synchronized
    fun pending(): List<PendingOp> = ops.toList()

    @Synchronized
    fun enqueue(sourceId: String, cardId: String, action: String, body: ActionBody.() -> ActionBody = { this }): PendingOp {
        val op = PendingOp(sourceId, cardId, action, ActionBody(opId = UUID.randomUUID().toString()).body())
        ops += op
        persist()
        return op
    }

    /** Sends the queued operations of [sourceId] in order; stops at the first network failure. */
    fun flush(sourceId: String, client: DqClient): List<FlushResult> {
        val results = mutableListOf<FlushResult>()
        for (op in pending().filter { it.sourceId == sourceId }) {
            val result = try {
                FlushResult.Sent(op, client.act(op.cardId, op.action, op.body))
            } catch (e: DqException) {
                if (e.permanent) FlushResult.Rejected(op, e) else FlushResult.Deferred(op, e)
            } catch (e: IOException) {
                FlushResult.Deferred(op, e)
            }
            results += result
            synchronized(this) {
                when (result) {
                    is FlushResult.Deferred -> replace(op, op.copy(attempts = op.attempts + 1, lastError = result.error.message))
                    else -> ops.removeAll { it.body.opId == op.body.opId }
                }
                persist()
            }
            if (result is FlushResult.Deferred) break
        }
        return results
    }

    private fun replace(old: PendingOp, new: PendingOp) {
        val i = ops.indexOfFirst { it.body.opId == old.body.opId }
        if (i >= 0) ops[i] = new
    }

    private fun persist() = store.save(DqJson.encodeToString(ops))
}
