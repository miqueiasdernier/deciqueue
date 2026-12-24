package deciqueue.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/**
 * Every place of the app that takes text: the field, its microphone and what
 * sends it ([send], told whether the microphone is idle).
 *
 * While it is in use, the whole of it stays in sight above the keyboard. The
 * scroll area alone only follows the line being typed, and a field that opens
 * at the end of a long card is born below what is visible: so it asks to be
 * shown when it gets the focus, whenever the keyboard changes the room there
 * is, and whenever its text or size changes. When not all of it fits, the
 * field wins over the button.
 *
 * [startFocused]: the field was opened by a tap that means "I want to write";
 * it takes the focus and the keyboard at once.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TextEntry(
    tag: String,
    fieldTag: String,
    label: String,
    value: String,
    onValue: (String) -> Unit,
    transcribe: Transcribe?,
    /** The transcription: it goes into [value], to be read and edited, and is never sent from here. */
    onSpoken: (String) -> Unit,
    startFocused: Boolean = false,
    placeholder: String? = null,
    singleLine: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    send: @Composable (idle: Boolean) -> Unit,
) {
    val whole = remember { BringIntoViewRequester() }
    val fieldOnly = remember { BringIntoViewRequester() }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    var focused by remember { mutableStateOf(false) }
    var voiceIdle by remember { mutableStateOf(true) }
    var size by remember { mutableStateOf(IntSize.Zero) }

    // Text that arrives from outside (a transcription, a kept draft) leaves the cursor at its end.
    var edited by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    if (edited.text != value) edited = TextFieldValue(value, TextRange(value.length))

    if (startFocused) LaunchedEffect(Unit) { focus.requestFocus(); keyboard?.show() }

    val keyboardHeight = WindowInsets.ime.getBottom(density)
    // As many lines as fit above the keyboard with the button: around them there is the top of the
    // app and of the card (about 170 dp), and the field's margins, its note and the button (about 120 dp).
    val room = with(density) { (LocalView.current.height - keyboardHeight).toDp() } - 290.dp
    val lines = (room.value / (24 * density.fontScale)).toInt().coerceIn(2, 5)
    LaunchedEffect(focused, voiceIdle, value, size, keyboardHeight) {
        if (!focused && voiceIdle) return@LaunchedEffect
        // The layout with the new size or keyboard comes first.
        withFrameNanos { }
        whole.bringIntoView()
        fieldOnly.bringIntoView()
    }

    Column(
        Modifier.fillMaxWidth().bringIntoViewRequester(whole).onSizeChanged { size = it }.onFocusChanged { focused = it.hasFocus },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.fillMaxWidth().bringIntoViewRequester(fieldOnly)) {
            VoiceField(tag, transcribe, onSpoken, onIdle = { voiceIdle = it }) { m ->
                OutlinedTextField(
                    edited, { edited = it; if (it.text != value) onValue(it.text) },
                    m.focusRequester(focus).testTag(fieldTag),
                    label = { Text(label) }, placeholder = placeholder?.let { { Text(it) } },
                    singleLine = singleLine, minLines = if (singleLine) 1 else 2,
                    // Past this the field scrolls inside.
                    maxLines = if (singleLine) 1 else lines,
                    keyboardOptions = keyboardOptions,
                )
            }
        }
        send(voiceIdle)
    }
}
