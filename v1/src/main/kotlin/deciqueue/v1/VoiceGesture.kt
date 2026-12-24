package deciqueue.v1

/**
 * The microphone button, as in messaging apps: hold to record, release to
 * send; slide up to lock (hands free, then Transcrever or Descartar); slide to the
 * side to cancel. Pure state, fed by the screen with finger movement (in
 * pixels, from where the press started) and time (in milliseconds), so the
 * rules are tested without a device.
 */
class VoiceGesture(
    /** How far up (pixels) the finger goes to lock the recording. */
    private val lockDistance: Float,
    /** How far to the side (pixels, either way) the finger goes to cancel. */
    private val cancelDistance: Float,
    /** Shorter recordings are dropped: a tap is not an answer. */
    private val minMillis: Long = MIN_MILLIS,
    /** A recording this long is sent by itself. */
    private val maxMillis: Long = MAX_MILLIS,
) {
    enum class Phase { IDLE, HOLDING, LOCKED }

    sealed interface Outcome {
        /** Record finished: transcribe it. */
        data class Send(val millis: Long) : Outcome
        /** Dropped on purpose (slid aside or Descartar). */
        data object Cancelled : Outcome
        /** Released too soon: tell the person to hold. */
        data object TooShort : Outcome
    }

    var phase = Phase.IDLE; private set
    private var startedAt = 0L

    /** How far toward cancelling (0..1), to fade the "deslize para cancelar" hint. */
    var cancelProgress = 0f; private set
    /** How far toward locking (0..1), to move the lock hint. */
    var lockProgress = 0f; private set

    fun elapsed(now: Long): Long = if (phase == Phase.IDLE) 0 else (now - startedAt).coerceAtLeast(0)

    /** The finger went down on the microphone: recording starts. */
    fun press(now: Long) {
        if (phase != Phase.IDLE) return
        phase = Phase.HOLDING
        startedAt = now
        cancelProgress = 0f
        lockProgress = 0f
    }

    /** The finger moved by ([dx], [dy]) from where it went down; up is negative. */
    fun move(dx: Float, dy: Float, now: Long): Outcome? {
        if (phase != Phase.HOLDING) return null
        cancelProgress = (kotlin.math.abs(dx) / cancelDistance).coerceIn(0f, 1f)
        lockProgress = (-dy / lockDistance).coerceIn(0f, 1f)
        return when {
            cancelProgress >= 1f -> finish(Outcome.Cancelled)
            lockProgress >= 1f -> {
                phase = Phase.LOCKED; null
            }
            else -> tick(now)
        }
    }

    /** The finger left the screen. While locked, nothing happens: Transcrever or Descartar decide. */
    fun release(now: Long): Outcome? = when (phase) {
        Phase.HOLDING -> finish(if (elapsed(now) < minMillis) Outcome.TooShort else Outcome.Send(elapsed(now)))
        else -> null
    }

    /** The screen was taken away (the app went to the background, the card closed): drop it. */
    fun abort(): Outcome? = if (phase == Phase.IDLE) null else finish(Outcome.Cancelled)

    /** Transcrever, in the locked bar. */
    fun send(now: Long): Outcome? = if (phase == Phase.LOCKED) finish(if (elapsed(now) < minMillis) Outcome.TooShort else Outcome.Send(elapsed(now))) else null

    /** Descartar, in the locked bar. */
    fun discard(): Outcome? = if (phase == Phase.LOCKED) finish(Outcome.Cancelled) else null

    /** Called while recording: at [maxMillis] the recording is sent by itself. */
    fun tick(now: Long): Outcome? =
        if (phase != Phase.IDLE && elapsed(now) >= maxMillis) finish(Outcome.Send(maxMillis)) else null

    private fun finish(o: Outcome): Outcome {
        phase = Phase.IDLE
        cancelProgress = 0f
        lockProgress = 0f
        return o
    }

    companion object {
        const val MIN_MILLIS = 700L
        const val MAX_MILLIS = 120_000L

        /** "0:07", "1:42": the clock shown while recording. */
        fun clock(millis: Long): String {
            val s = millis / 1000
            return "%d:%02d".format(s / 60, s % 60)
        }
    }
}
