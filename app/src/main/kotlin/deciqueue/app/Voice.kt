package deciqueue.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import deciqueue.v1.VoiceGesture
import kotlinx.coroutines.delay
import java.io.File
import java.util.UUID

/** Records one answer at a time. The app uses the microphone; the UI tests pass a fake. */
interface Recorder {
    /** Starts recording; false when the microphone could not be opened. */
    fun start(): Boolean
    /** The loudness right now, 0..1, for the wave. */
    fun level(): Float
    /** Stops and returns the recording (null when there is nothing usable); nothing is kept on disk. */
    fun stop(): ByteArray?
    /** Stops and throws the recording away. */
    fun cancel()
    /** The media type of what [stop] returns. */
    val contentType: String get() = "audio/mp4"
}

/** AAC in MP4, 16 kHz mono: about 240 KB for two minutes, under the relay's limit. */
class MicRecorder(private val context: Context) : Recorder {
    private var recorder: MediaRecorder? = null
    private var file: File? = null

    override fun start(): Boolean {
        val out = File(context.cacheDir, "voice-${UUID.randomUUID()}.m4a")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        return try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(16_000)
            r.setAudioChannels(1)
            r.setAudioEncodingBitRate(16_000)
            r.setOutputFile(out.path)
            r.prepare()
            r.start()
            recorder = r; file = out
            true
        } catch (e: Exception) {
            r.release(); out.delete()
            false
        }
    }

    override fun level(): Float = runCatching { (recorder?.maxAmplitude ?: 0) / 32767f }.getOrDefault(0f)

    override fun stop(): ByteArray? {
        val r = recorder ?: return null
        val f = file
        recorder = null; file = null
        // stop() throws when nothing was recorded yet.
        val ok = runCatching { r.stop() }.isSuccess
        r.release()
        return try {
            if (ok && f != null && f.length() > 0) f.readBytes() else null
        } finally {
            f?.delete()
        }
    }

    override fun cancel() {
        val r = recorder ?: return
        val f = file
        recorder = null; file = null
        runCatching { r.stop() }
        r.release()
        f?.delete()
    }
}

/** Where the mic gets its recorder: the device's microphone, or the UI tests' fake. */
val LocalRecorder = staticCompositionLocalOf<(Context) -> Recorder> { { MicRecorder(it) } }

/** The clock of the recording (milliseconds); the UI tests move it by hand. */
val LocalVoiceClock = staticCompositionLocalOf<() -> Long> { { android.os.SystemClock.uptimeMillis() } }

/** Whether the system would still show its own permission question; after a lasting refusal only its settings can allow it. */
internal fun canAskForMicrophone(context: Context) =
    (context as? Activity)?.let { ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.RECORD_AUDIO) } ?: true

/** The app's page in the system settings, where a refused permission can be allowed. */
internal fun openAppSettings(context: Context) =
    context.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))

/** Turns a recording into text, then calls back on the main thread with the text or the reason it failed. */
typealias Transcribe = (audio: ByteArray, contentType: String, done: (Result<String>) -> Unit) -> Unit

private val MicIcon: ImageVector by lazy {
    ImageVector.Builder("Mic", 24.dp, 24.dp, 24f, 24f).apply {
        addPath(
            addPathNodes(
                "M12,14c1.66,0 2.99,-1.34 2.99,-3L15,5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v6c0,1.66 1.34,3 3,3z" +
                    "M17.3,11c0,3 -2.54,5.1 -5.3,5.1S6.7,14 6.7,11L5,11c0,3.41 2.72,6.23 6,6.72L11,21h2v-3.28c3.28,-0.48 6,-3.3 6,-6.72h-1.7z",
            ),
            fill = SolidColor(Color.Black),
        )
    }.build()
}

/** Below this loudness (0..1, about -34 dBFS) the whole recording counts as silence. */
private const val SILENCE = 0.02f

private enum class VoiceState { IDLE, HOLDING, LOCKED, TRANSCRIBING }

/**
 * A text field with a microphone beside it, as in messaging apps: hold the
 * mic to record and release to finish; slide up to lock (then Pronto or
 * Descartar); slide to the side to cancel. While recording, the clock and the
 * wave cover the field; the field itself stays, so the focus and the keyboard
 * stay too and nothing moves under the finger. The recording is transcribed
 * and handed to [onSpoken], which puts it in the field: nothing is sent until
 * the person has read it and taps the button.
 *
 * [field] is the text field itself; [tag] names the mic ("mic-$tag") and the
 * recording bar ("voice-$tag") for the tests.
 */
@Composable
fun VoiceField(
    tag: String,
    transcribe: Transcribe?,
    onSpoken: (String) -> Unit,
    /** False while recording or transcribing: what is written is not complete yet. */
    onIdle: (Boolean) -> Unit = {},
    field: @Composable (Modifier) -> Unit,
) {
    val context = LocalContext.current
    val makeRecorder = LocalRecorder.current
    val clock = LocalVoiceClock.current
    val density = LocalDensity.current
    val gesture = remember {
        with(density) { VoiceGesture(lockDistance = 72.dp.toPx(), cancelDistance = 110.dp.toPx()) }
    }
    var state by remember { mutableStateOf(VoiceState.IDLE) }
    var elapsed by remember { mutableStateOf(0L) }
    var lockProgress by remember { mutableStateOf(0f) }
    var cancelProgress by remember { mutableStateOf(0f) }
    var hint by remember { mutableStateOf<String?>(null) }
    val levels = remember { mutableStateListOf<Float>() }
    // The loudest moment of the recording: silence is not sent (transcription services invent words for it).
    var peak by remember { mutableStateOf(0f) }
    var recorder by remember { mutableStateOf<Recorder?>(null) }
    // After a refusal the field says so and offers the way to allow it; writing goes on as usual.
    var refused by rememberSaveable { mutableStateOf(false) }
    val spoken by rememberUpdatedState(onSpoken)
    val idle by rememberUpdatedState(onIdle)
    LaunchedEffect(state) { idle(state == VoiceState.IDLE) }

    fun granted() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        refused = !ok
        hint = if (ok) "Pronto. Segure o microfone para gravar." else null
    }
    // Allowed in the system settings meanwhile.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME && refused && granted()) refused = false }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    fun outcome(o: VoiceGesture.Outcome?) {
        o ?: return
        val r = recorder
        recorder = null
        lockProgress = 0f; cancelProgress = 0f
        when (o) {
            is VoiceGesture.Outcome.Cancelled -> { r?.cancel(); state = VoiceState.IDLE; hint = "Gravação descartada." }
            is VoiceGesture.Outcome.TooShort -> { r?.cancel(); state = VoiceState.IDLE; hint = "Segure o microfone enquanto fala." }
            is VoiceGesture.Outcome.Send -> {
                // The microphone's level is the loudest moment since the last reading: read it once more.
                r?.let { peak = maxOf(peak, it.level()) }
                val audio = r?.stop()
                if (audio != null && peak < SILENCE) {
                    state = VoiceState.IDLE; hint = "Não ouvi sua voz. Fale mais perto do microfone ou escreva."
                    return
                }
                if (audio == null || transcribe == null) {
                    state = VoiceState.IDLE; hint = "Não deu para gravar. Tente de novo ou escreva."
                    return
                }
                state = VoiceState.TRANSCRIBING
                transcribe(audio, r.contentType) { result ->
                    state = VoiceState.IDLE
                    val text = result.getOrNull()?.trim().orEmpty()
                    when {
                        result.isFailure -> hint = result.exceptionOrNull()?.message ?: "Não deu para transcrever. Tente de novo ou escreva."
                        text.isEmpty() -> hint = "Não entendi o áudio. Tente de novo ou escreva."
                        else -> { hint = "Confira o texto antes de enviar."; spoken(text) }
                    }
                }
            }
        }
    }

    // The clock, the wave and the two-minute limit.
    LaunchedEffect(state) {
        if (state != VoiceState.HOLDING && state != VoiceState.LOCKED) return@LaunchedEffect
        while (true) {
            val now = clock()
            elapsed = gesture.elapsed(now)
            val level = recorder?.level() ?: 0f
            peak = maxOf(peak, level)
            levels.add(level)
            if (levels.size > 48) levels.removeAt(0)
            outcome(gesture.tick(now))
            delay(90)
        }
    }
    // Leaving the card drops a recording in progress.
    DisposableEffect(Unit) { onDispose { gesture.abort(); recorder?.cancel(); recorder = null } }

    val recording = state == VoiceState.HOLDING || state == VoiceState.LOCKED
    // Where the mic is, to follow the finger on the screen even if the layout moves.
    val micAt = remember { arrayOfNulls<LayoutCoordinates>(1) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                Box(if (recording) Modifier.alpha(0f).clearAndSetSemantics { } else Modifier) { field(Modifier.fillMaxWidth()) }
                if (recording) {
                    // Touches stop here: the field under it is not being edited now.
                    Column(Modifier.fillMaxWidth().heightIn(min = 64.dp).pointerInput(Unit) { detectTapGestures { } }.testTag("voice-$tag"), verticalArrangement = Arrangement.Center) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Clock(elapsed)
                            Wave(levels, Modifier.weight(1f))
                        }
                        if (state == VoiceState.HOLDING) Text(
                            "‹ deslize para cancelar · ↑ para travar",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 1f - cancelProgress * 0.8f),
                            modifier = Modifier.testTag("voice-hint-gesture"),
                        )
                    }
                }
            }
            if (transcribe != null && state != VoiceState.LOCKED) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (state == VoiceState.HOLDING) {
                        Icon(Icons.Default.Lock, contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f + 0.6f * lockProgress),
                            modifier = Modifier.size(18.dp).testTag("voice-lock-hint"))
                    }
                    val busy = state == VoiceState.TRANSCRIBING
                    Box(
                        Modifier.size(if (recording) 56.dp else 48.dp).clip(CircleShape)
                            .background(if (recording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primaryContainer)
                            .semantics(mergeDescendants = true) { contentDescription = "Segure para falar em vez de escrever"; role = Role.Button }
                            .testTag("mic-$tag")
                            .onGloballyPositioned { micAt[0] = it }
                            .pointerInput(busy) {
                                if (busy) return@pointerInput
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    down.consume()
                                    if (!granted()) {
                                        ask.launch(Manifest.permission.RECORD_AUDIO)
                                        return@awaitEachGesture
                                    }
                                    val r = makeRecorder(context)
                                    if (!r.start()) {
                                        hint = "O microfone não abriu. Tente de novo ou escreva."
                                        return@awaitEachGesture
                                    }
                                    recorder = r
                                    levels.clear()
                                    peak = 0f
                                    hint = null
                                    val from = onScreen(micAt[0], down.position)
                                    gesture.press(clock())
                                    state = VoiceState.HOLDING
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                        val now = clock()
                                        if (!ch.pressed) {
                                            ch.consume()
                                            outcome(gesture.release(now))
                                            break
                                        }
                                        val d = onScreen(micAt[0], ch.position) - from
                                        ch.consume()
                                        val o = gesture.move(d.x, d.y, now)
                                        lockProgress = gesture.lockProgress
                                        cancelProgress = gesture.cancelProgress
                                        if (o != null) { outcome(o); break }
                                        if (gesture.phase == VoiceGesture.Phase.LOCKED) { state = VoiceState.LOCKED; break }
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (busy) Text("…", color = MaterialTheme.colorScheme.onPrimaryContainer)
                        else Icon(MicIcon, contentDescription = null,
                            tint = if (recording) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
            }
        }
        if (state == VoiceState.LOCKED) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { outcome(gesture.discard()) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), modifier = Modifier.weight(1f).testTag("voice-discard")) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp)); Text("Descartar", maxLines = 1, softWrap = false)
                }
                Button(onClick = { outcome(gesture.send(clock())) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), modifier = Modifier.weight(1f).testTag("voice-send")) {
                    Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp)); Text("Pronto", maxLines = 1, softWrap = false)
                }
            }
        }
        if (state == VoiceState.TRANSCRIBING) {
            Text("Transcrevendo o áudio…", style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("voice-busy"))
        }
        if (refused) {
            Row(Modifier.fillMaxWidth().testTag("mic-refused"), verticalAlignment = Alignment.CenterVertically) {
                Text("O microfone não está liberado para o DeciQueue. Você pode escrever, ou liberar para falar.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                TextButton(onClick = { if (canAskForMicrophone(context)) ask.launch(Manifest.permission.RECORD_AUDIO) else openAppSettings(context) },
                    modifier = Modifier.testTag("mic-allow")) { Text("Liberar") }
            }
        }
        hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("voice-hint")) }
    }
}

private fun onScreen(at: LayoutCoordinates?, p: Offset) = if (at?.isAttached == true) at.localToRoot(p) else p

@Composable
private fun Clock(millis: Long) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(MaterialTheme.colorScheme.error))
        Spacer(Modifier.width(6.dp))
        Text(VoiceGesture.clock(millis), style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("voice-clock"))
    }
}

/** The last few seconds of loudness, newest on the right. */
@Composable
private fun Wave(levels: List<Float>, modifier: Modifier) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(modifier.height(28.dp).testTag("voice-wave")) {
        val n = 48
        val step = size.width / n
        val bar = step * 0.6f
        val start = n - levels.size
        for (i in 0 until n) {
            val v = if (i < start) 0f else kotlin.math.sqrt(levels[i - start].coerceIn(0f, 1f))
            val h = (size.height * (0.08f + 0.92f * v))
            drawRoundRect(color, Offset(i * step, (size.height - h) / 2), Size(bar, h), CornerRadius(bar / 2))
        }
    }
}
