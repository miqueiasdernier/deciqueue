package deciqueue.app

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.MutableState
import deciqueue.v1.DeckFilter
import deciqueue.v1.Decks
import deciqueue.v1.Origins
import deciqueue.v1.OriginLines
import deciqueue.v1.RichText
import java.time.Instant
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import deciqueue.v1.AppConnection
import deciqueue.v1.CardOption
import deciqueue.v1.Actions
import deciqueue.v1.ConnectionStatus
import deciqueue.v1.Kinds
import deciqueue.v1.SpokenText
import deciqueue.v1.States
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign

/*
 * The desk as a cascade (UI proposal C): the card on the desk whole at the top,
 * the rest of the queue below it as colored strips. Dragging the top card to
 * either side skips it; answering is only ever a tap on a button.
 */

private val Strip = 44.dp
private const val STRIPS = 4
private val CardShape = RoundedCornerShape(22.dp)

/** A card is lighter than the page in both themes, so it reads as an object on the table. */
private fun cardColor(c: androidx.compose.material3.ColorScheme) =
    if (c.background.luminance() < 0.5f) c.surfaceContainerHighest else c.surfaceContainerLowest

fun urgencyColor(u: String) = when (u) {
    "now" -> Color(0xFFE5484D)
    "today" -> Color(0xFFF59F00)
    "week" -> Color(0xFF12B886)
    else -> Color(0xFF868E96)
}

fun urgencyText(u: String) = when (u) { "now" -> "agora"; "today" -> "hoje"; "week" -> "esta semana"; else -> "quando der" }

private fun kindText(k: String) = when (k) { Kinds.YES_NO -> "sim ou não"; Kinds.CHOICE -> "escolha"; Kinds.READ -> "ler e responder"; else -> "texto livre" }

/** The top card's motion, shared by the card and the buttons that make it leave. */
private class Motion {
    val drag = Animatable(0f)
    val lift = Animatable(0f)
}

private fun thresholdFeedback() = if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE else HapticFeedbackConstants.CLOCK_TICK
private fun confirmFeedback() = if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun DeskScreen(
    state: UiState,
    vm: DeskActions,
    drafts: MutableMap<String, String> = remember { mutableStateMapOf() },
    filter: MutableState<List<String>> = rememberSaveable { mutableStateOf(emptyList()) },
) {
    // The categories the person picked filter the desk on the card fields, at once (§4.4).
    val picks = remember(state) { deckPicks(state) }
    val deckFilter = DeckFilter(picks.filter { it.key in filter.value }.toSet())
    val now = Instant.now()
    val inFilter = { d: DeskCard -> deckFilter.matches(d.connection.id, d.card, now) }
    val filterKey = filter.value.sorted().joinToString("|")
    // The card on screen holds: a sync, new cards or a new order never swap it or move the
    // deck while the person reads, types or records. The queue applies when the person acts
    // on the card (it leaves), closes the opened card, asks for the news, or picks another
    // category (the hold belongs to one filter).
    var heldKey by rememberSaveable { mutableStateOf<String?>(null) }
    var heldOrder by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var heldFor by rememberSaveable { mutableStateOf("") }
    val known = remember(state) { (state.all + state.aside + listOfNotNull(state.desk)).associateBy { it.key } }
    val liveAll = remember(state, filterKey) { state.all.filter(inFilter) }
    val live = if (state.picked != null) state.desk else state.desk?.takeIf(inFilter) ?: liveAll.firstOrNull()
    val liveOrder = remember(liveAll) { liveAll.map { it.key } }
    val held = if (heldFor == filterKey) heldKey?.let { known[it] } else null
    val top = state.picked?.let { known[it] } ?: held ?: live
    val order = if (top != null && top.key == heldKey && heldFor == filterKey) heldOrder else liveOrder
    SideEffect {
        if (top?.key != heldKey || heldFor != filterKey) { heldKey = top?.key; heldOrder = liveOrder; heldFor = filterKey }
    }
    val release = { heldKey = null }
    val news = top != null && state.picked == null && (live?.key != top.key || liveOrder != order)
    val cards = remember(top, order, known) { top?.let { d -> listOf(d) + order.mapNotNull { known[it] }.filter { it.key != d.key } }.orEmpty() }
    val active = state.connections.filter { it.status == ConnectionStatus.ACTIVE }
    val loading = active.isNotEmpty() && active.all { it.queue == null && it.cards.isEmpty() }
    var details by remember { mutableStateOf(false) }
    val motion = remember(top?.key) { Motion() }
    val scope = rememberCoroutineScope()
    val view = LocalView.current

    // Makes the top card rise and fade, then acts; if the card stays (the action failed), it comes back.
    val leave: (() -> Unit) -> Unit = { action ->
        details = false
        view.performHapticFeedback(confirmFeedback())
        scope.launch {
            motion.lift.animateTo(1f, tween(220))
            action()
            delay(1500)
            motion.lift.animateTo(0f, spring())
        }
    }
    val skip: () -> Unit = {
        top?.let { c ->
            details = false
            scope.launch {
                motion.drag.animateTo(1400f, spring(stiffness = Spring.StiffnessMediumLow))
                view.performHapticFeedback(confirmFeedback())
                vm.skip(c)
                delay(1500)
                motion.drag.snapTo(0f)
            }
        }
    }

    top?.let { c -> LaunchedEffect(c.key, c.card.version) { vm.presented(c) } }
    // Another card on screen (the held one left: answered, gone): the opened card closes rather than show it.
    LaunchedEffect(top?.key) { details = false }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        DeckChips(state, picks, deckFilter, cards.size, news, onNews = release,
            // A category picked now wins over a card picked from the list.
            onFilter = { filter.value = it; if (state.picked != null) vm.pick(null) })
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp)) {
            // A large system font needs a taller cover: it takes the room of a strip or two.
            val least = (190.dp * LocalDensity.current.fontScale).coerceIn(190.dp, 300.dp)
            val cardHeight = (maxHeight - Strip * STRIPS - 16.dp).coerceIn(least, 300.dp)
            val room = maxHeight
            when {
                loading -> LoadingCascade(cardHeight)
                cards.isEmpty() && !deckFilter.isAll -> EmptyFilter { filter.value = emptyList() }
                cards.isEmpty() -> EmptyDesk()
                else -> Box(Modifier.fillMaxSize().padding(horizontal = 6.dp)) {
                    // Behind the top card only bands show, and only as many as fit above the bar.
                    val fit = ((room - cardHeight - 12.dp) / Strip).toInt().coerceIn(0, STRIPS)
                    cards.take(fit + 1).forEachIndexed { i, c ->
                        key(c.key) {
                            CascadeCard(c, i, cardHeight, if (i == 0) motion else null, vm,
                                onOpen = { details = true }, onSkip = { vm.skip(c) })
                        }
                    }
                }
            }
        }
        if (top != null) ActionBar(top, vm, leave, skip, onDetails = { details = true })
    }

    if (details && top != null) {
        val actions = DetailsActions(
            answerOption = { c, o -> vm.answerOption(c, o) }, answerText = { c, t, a -> vm.answerText(c, t, a) },
            openLink = { vm.openLink(it) }, skip = { vm.skip(it) }, snooze = { c, m -> vm.snooze(c, m) },
            mark = { vm.mark(it) }, requestContext = { c, t, a -> vm.requestContext(c, t, a) },
            transcribe = { c, audio, type, done -> vm.transcribe(c, audio, type, done) },
            backToDesk = if (state.picked != null) ({ vm.pick(null) }) else null,
            decline = { vm.decline(it) },
        )
        OpenedCard(top, actions, leave, onClose = { details = false; release() }, drafts = drafts)
    }
    }
}

/**
 * The categories to pick: the standard ones once for every client (contract §4.4, those any
 * client lists as flow decks) and each client's own decks for that client.
 */
internal fun deckPicks(state: UiState): List<DeckFilter.Pick> {
    val connections = state.connections.filter { it.status == ConnectionStatus.ACTIVE }
    val decks = connections.flatMap { c -> c.queue?.decks.orEmpty().filter { it.flow }.map { c to it } }
    val standard = Decks.STANDARD.filter { it != Decks.ALL }
        .mapNotNull { id -> decks.firstOrNull { it.second.id == id }?.let { DeckFilter.Pick(it.second) } }
    val own = decks.filter { it.second.id !in Decks.STANDARD }.map { (c, d) -> DeckFilter.Pick(d, c.id) }
    return standard + own
}

@Composable
private fun DeckChips(
    state: UiState, picks: List<DeckFilter.Pick>, filter: DeckFilter, count: Int, news: Boolean,
    onNews: () -> Unit, onFilter: (List<String>) -> Unit,
) {
    val total = state.all.size
    val now = Instant.now()
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (filter.isAll) "$count na fila" else "$count de $total na fila", Modifier.padding(end = 8.dp).testTag("queue-count"),
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        if (news) {
            // The queue changed behind the card on screen: only a hint, applied when asked.
            Text("• novidades", Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onNews).padding(horizontal = 6.dp, vertical = 4.dp)
                .semantics { contentDescription = "Há novidades na fila. Toque para atualizar." }.testTag("queue-news"),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
        }
        // A plain scrolling row: every chip exists (few of them), so each can be reached and read.
        if (picks.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = filter.isAll, onClick = { onFilter(emptyList()) },
                label = { Text("Todos $total") }, modifier = Modifier.testTag("deck-all"))
            picks.forEach { p -> key(p.key) {
                // The count is what this category alone shows, read from the cards on hand.
                val alone = DeckFilter(setOf(p))
                val n = state.all.count { alone.matches(it.connection.id, it.card, now) }
                FilterChip(
                    selected = filter.has(p.key),
                    onClick = { onFilter(filter.toggle(p).picks.map { it.key }) },
                    label = { Text("${deckLabel(p.deck.id, p.deck.label)} $n") },
                    modifier = Modifier.testTag("deck-${p.deck.id}"),
                )
            } }
        }
    }
}

@Composable
private fun EmptyFilter(onAll: () -> Unit) {
    Column(Modifier.fillMaxSize().testTag("empty-filter"), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Nenhum card nesta combinação", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        TextButton(onClick = onAll, modifier = Modifier.testTag("filter-clear")) { Text("Ver todos") }
    }
}

/** Card look: two thin edges under it for thickness, a soft shadow, the surface. */
private fun Modifier.cardSurface(edge: Color, surface: Color, elevation: Dp) = this
    .shadow(elevation, CardShape, clip = false)
    .drawBehind {
        val r = CornerRadius(22.dp.toPx())
        drawRoundRect(edge.copy(alpha = 0.5f), topLeft = Offset(0f, 2.dp.toPx()), size = size, cornerRadius = r)
        drawRoundRect(edge, topLeft = Offset(0f, 1.dp.toPx()), size = size, cornerRadius = r)
    }
    .clip(CardShape)
    .background(surface)

@Composable
private fun CascadeCard(
    c: DeskCard, index: Int, cardHeight: Dp, shared: Motion?, vm: DeskActions,
    onOpen: () -> Unit, onSkip: () -> Unit,
) {
    val motion = shared ?: remember { Motion() }
    val top = index == 0
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val density = LocalDensity.current
    val canSkip = c.connection.supports(Actions.SKIP)
    val threshold = with(density) { 96.dp.toPx() }

    val y by animateDpAsState(if (top) 0.dp else cardHeight + 12.dp + Strip * (index - 1),
        spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow), label = "y")
    val scale by animateFloatAsState(1f - 0.02f * index, spring(dampingRatio = 0.8f), label = "scale")
    val enter = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        delay(index * 60L)
        enter.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessLow))
    }
    var armed by remember { mutableStateOf(false) }

    val gesture = if (!top) Modifier else Modifier.pointerInput(c.key, canSkip) {
        val tracker = VelocityTracker()
        detectHorizontalDragGestures(
            onDragStart = { tracker.resetTracking(); armed = false },
            onDragEnd = {
                val v = tracker.calculateVelocity().x
                val x = motion.drag.value
                scope.launch {
                    if (canSkip && (abs(x) >= threshold || (abs(x) > threshold / 3 && abs(v) > 1500f))) {
                        val dir = if (x != 0f) sign(x) else sign(v)
                        motion.drag.animateTo(dir * size.width * 1.3f, spring(stiffness = Spring.StiffnessMediumLow), initialVelocity = v)
                        view.performHapticFeedback(confirmFeedback())
                        onSkip()
                        delay(1500)
                        motion.drag.snapTo(0f)
                    } else {
                        motion.drag.animateTo(0f, spring(dampingRatio = 0.55f, stiffness = 380f), initialVelocity = v)
                    }
                }
            },
            onDragCancel = { scope.launch { motion.drag.animateTo(0f, spring()) } },
        ) { change, amount ->
            change.consume()
            tracker.addPosition(change.uptimeMillis, change.position)
            val next = motion.drag.value + if (canSkip) amount else amount * 0.3f
            scope.launch { motion.drag.snapTo(next) }
            val past = canSkip && abs(next) >= threshold
            if (past != armed) {
                armed = past
                if (past) view.performHapticFeedback(thresholdFeedback())
            }
        }
    }

    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .zIndex(if (top) 100f else index.toFloat())
            .fillMaxWidth()
            // The cover of the top card has a fixed size; the others show only their band.
            .height(if (top) cardHeight else Strip)
            .graphicsLayer {
                translationY = y.toPx() + enter.value * 900.dp.toPx() - motion.lift.value * 170.dp.toPx()
                translationX = motion.drag.value
                rotationZ = motion.drag.value / size.width * 6f
                val s = scale * (1f - 0.12f * motion.lift.value)
                scaleX = s; scaleY = s
                alpha = 1f - motion.lift.value
            }
            .then(gesture)
            .cardSurface(colors.outlineVariant, cardColor(colors), if (top) 10.dp else 4.dp)
            .clickable { if (top) onOpen() else vm.pick(c) }
            .semantics {
                if (top && canSkip) customActions = listOf(CustomAccessibilityAction("Pular") { onSkip(); true })
            }
            .testTag(if (top) "desk-card" else "strip-${c.card.ref}"),
    ) {
        if (top) CardCover(c) else Band(c, peek = true)
        if (top) {
            Text("PULAR",
                Modifier.align(Alignment.TopCenter).padding(top = 60.dp)
                    .graphicsLayer {
                        alpha = min(1f, abs(motion.drag.value) / threshold)
                        rotationZ = -10f
                    }
                    .background(cardColor(colors), RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                color = colors.onSurfaceVariant, fontWeight = FontWeight.ExtraBold,
                style = MaterialTheme.typography.titleLarge)
        }
    }
}

/**
 * The colored band. Behind the top card ([peek]) it is all that shows, so it
 * carries who asks and the question; on a whole card, where both come right
 * below in full, it carries the card's reference.
 */
@Composable
private fun Band(c: DeskCard, peek: Boolean = false) {
    val card = c.card
    val title = if (peek) Origins.of(card, c.connection.clientName).short + " · " + RichText.plain(card.question) else card.ref
    Row(
            Modifier.fillMaxWidth().height(Strip).background(urgencyColor(card.urgency)).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text((if (card.important) "★ " else "") + title,
                Modifier.weight(1f).testTag("band-text"), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            Text(urgencyText(card.urgency), Modifier.padding(start = 8.dp), color = Color.White,
                style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun Footer(c: DeskCard, origin: OriginLines) {
    val card = c.card
    // A gap always separates the two: a long origin is cut short, never glued
    // to the kind ("…(Google próprio)escolha").
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        // Not what the first line of the cover already says ([origin]).
        Text(listOfNotNull(Origins.name(c.connection.clientName), Origins.front(card)).distinct().filter { it != origin.head && it != origin.short }.joinToString(" · "),
            Modifier.weight(1f).testTag("footer-source"), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(kindText(card.kind) + if (card.overdue) " · atrasado" else "", Modifier.testTag("footer-kind"),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

/**
 * The cover of the card on the desk: its title and a short summary, nothing
 * to scroll and nothing that answers. Tapping it opens the card, where the
 * whole content and every answer are.
 */
@Composable
internal fun CardCover(c: DeskCard) {
    val card = c.card
    val origin = Origins.of(card, c.connection.clientName)
    Column(Modifier.fillMaxSize().testTag("card-cover")) {
        Band(c)
        // The footer takes its height first; a long question or a large font shortens what is above
        // it (a small screen with font 1.3 used to leave the footer no height at all).
        Column(Modifier.weight(1f).fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp)) {
            // Who asks, in one line: filled by the client from its records (§4.2 origin). The rest of it is in the opened card.
            Text(origin.head, Modifier.testTag("origin"), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) { CoverText(card.question, card.context.orEmpty(), maxWidth, maxHeight) }
        }
        Box(Modifier.padding(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 16.dp)) { Footer(c, origin) }
    }
}

/**
 * The question and the start of the context, sized to be read whole: a longer
 * question gets smaller letters, and the summary stops after the last sentence
 * or item that fits. A question no size can fit is not shown in part: the
 * cover says to open the card.
 */
@Composable
private fun CoverText(question: String, summary: String, width: Dp, height: Dp) {
    val type = MaterialTheme.typography
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val limits = with(density) { Constraints(maxWidth = width.roundToPx()) }
    val room = with(density) { height.toPx() }
    val title = inlineText(question)
    val styles = listOf(type.headlineSmall to 3, type.titleLarge to 4, type.titleMedium to 6, type.bodyMedium to 9, type.bodySmall to Int.MAX_VALUE)
        .map { (style, lines) -> style.copy(fontWeight = FontWeight.Bold) to lines }
    val fits = remember(title, styles, limits, room, density) {
        styles.firstNotNullOfOrNull { (style, lines) ->
            val m = measurer.measure(title, style, constraints = limits)
            (style to m.size.height.toFloat()).takeIf { m.lineCount <= lines && m.size.height <= room }
        }
    }
    if (fits == null) {
        val notice = type.bodyMedium.copy(fontWeight = FontWeight.Bold)
        val whole = "Pergunta longa: abra o card para ler inteira"
        Text(if (measurer.measure(whole, notice, constraints = limits).size.height <= room) whole else "Abrir card", Modifier.testTag("question"), style = notice)
        return
    }
    val (style, used) = fits
    val body = type.bodyMedium
    val gap = 8.dp
    val openings = remember(summary) { RichText.openings(summary) }
    val left = room - used - with(density) { gap.toPx() }
    val shown = remember(openings, left, limits, body, density) {
        // Texts are short (contract §4.2) and the first that does not fit ends the search.
        openings.takeWhile { left > 0 && measurer.measure(summaryString(it), body, constraints = limits).size.height <= left }.lastOrNull().orEmpty()
    }
    Column {
        Text(title, Modifier.testTag("question"), style = style)
        if (shown.isNotEmpty()) Text(summaryText(shown), Modifier.padding(top = gap).testTag("cover-summary"), style = body,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ActionBar(c: DeskCard, vm: DeskActions, leave: (() -> Unit) -> Unit, skip: () -> Unit, onDetails: () -> Unit) {
    val conn = c.connection
    var snoozing by remember(c.key) { mutableStateOf(false) }
    // Opaque and in front: the last cards of the cascade slide under it. A
    // block of its own, set apart from the system navigation bar below.
    Row(
        Modifier.zIndex(1f).fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(vertical = 6.dp).testTag("action-bar"),
        horizontalArrangement = Arrangement.SpaceAround,
    ) {
        // Nothing here answers: the answers are on the card.
        if (conn.supports(Actions.SNOOZE)) Box {
            BarButton(Icons.Default.DateRange, "Adiar", "bar-snooze") { snoozing = true }
            DropdownMenu(expanded = snoozing, onDismissRequest = { snoozing = false }) {
                listOf(60 to "Por 1 hora", 240 to "Por 4 horas", 1440 to "Até amanhã").forEach { (m, label) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { snoozing = false; leave { vm.snooze(c, m) } },
                        modifier = Modifier.testTag("bar-snooze-$m"))
                }
            }
        }
        BarButton(Icons.Default.Info, "Abrir", "bar-details") { onDetails() }
        if (conn.supports(Actions.SKIP)) BarButton(Icons.Default.ArrowForward, "Pular", "bar-skip") { skip() }
    }
}

@Composable
private fun BarButton(icon: ImageVector, label: String, tag: String, tint: Color = Color.Unspecified, onClick: () -> Unit) {
    val color = if (tint == Color.Unspecified) MaterialTheme.colorScheme.onSurfaceVariant else tint
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp).testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = label, tint = color)
        Text(label, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1)
    }
}

/** Everything about the card, in the sheet: context, link, the text answer and the other actions. The options are on the card. */
/** What the desk asks of the app: the view model in the app, a recorder in the UI tests. */
interface DeskActions {
    fun pick(c: DeskCard?)
    fun presented(c: DeskCard)
    fun answerOption(c: DeskCard, optionId: String)
    fun answerText(c: DeskCard, text: String, fromAudio: Boolean)
    fun skip(c: DeskCard)
    fun snooze(c: DeskCard, minutes: Int)
    fun mark(c: DeskCard)
    fun openLink(c: DeskCard)
    fun requestContext(c: DeskCard, text: String, fromAudio: Boolean)
    fun transcribe(c: DeskCard, audio: ByteArray, contentType: String, done: (Result<String>) -> Unit)
    /** Deletes the card without answering (decline): it leaves the queue for good. */
    fun decline(c: DeskCard) {}
}

/** What the opened card can do: the desk passes the view model's actions, the UI tests pass recorders. */
class DetailsActions(
    val answerOption: (DeskCard, String) -> Unit = { _, _ -> },
    /** Text typed, or spoken (then [fromAudio] is true). */
    val answerText: (DeskCard, String, Boolean) -> Unit = { _, _, _ -> },
    /** Asks the client for a one-time, read-only URL of a protected link (open_link). */
    val openLink: (DeskCard) -> Unit = {},
    /** Opens a URL in the browser; the UI tests record it. Null: the system browser. */
    val openUrl: ((String) -> Unit)? = null,
    val skip: (DeskCard) -> Unit = {},
    val snooze: (DeskCard, Int) -> Unit = { _, _ -> },
    val mark: (DeskCard) -> Unit = {},
    val requestContext: (DeskCard, String, Boolean) -> Unit = { _, _, _ -> },
    /** Turns a recording into text; null hides the microphones. */
    val transcribe: ((DeskCard, ByteArray, String, (Result<String>) -> Unit) -> Unit)? = null,
    /** Set when the card was picked from the list: a way back to the desk's own order. */
    val backToDesk: (() -> Unit)? = null,
    /** Deletes the card without answering, after the person confirms (decline). */
    val decline: (DeskCard) -> Unit = {},
)

/**
 * The opened card: a card (band, edges, surface) over the dimmed desk, with
 * the whole content and every answer. It is drawn in the app's own window,
 * not in a dialog window of its own: the app's window already makes room for
 * the status bar, the navigation bar or gesture area, display cutouts and the
 * keyboard, and a dialog window on Android 15 (edge to edge) did not, which
 * left the "Fechar" button behind the gesture bar. The card still applies the
 * safe-drawing insets itself (zero when the app already did), so it holds
 * wherever it is placed, and scrolls inside what is left down to its last
 * button.
 */
@Composable
internal fun OpenedCard(c: DeskCard, actions: DetailsActions, leave: (() -> Unit) -> Unit, onClose: () -> Unit, drafts: MutableMap<String, String> = remember { mutableStateMapOf() }) {
    BackHandler(onBack = onClose)
    val colors = MaterialTheme.colorScheme
    val close by rememberUpdatedState(onClose)
    Box(
        Modifier.fillMaxSize().zIndex(2f)
            .background(Color.Black.copy(alpha = 0.45f))
            // The dimmed space around the card closes it. Touch only: a clickable here, or on the
            // card, would make the screen reader read the whole card as a single control.
            .pointerInput(Unit) { detectTapGestures { close() } }
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 6.dp, vertical = 8.dp)
            .testTag("opened-card"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.fillMaxWidth().cardSurface(colors.outlineVariant, cardColor(colors), 12.dp)
                // Taps on the card stay on the card.
                .pointerInput(Unit) { detectTapGestures { } }
                .testTag("details-card"),
        ) {
            Band(c)
            CardDetails(c, actions, leave, onClose, drafts, Modifier.weight(1f, fill = false))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardDetails(c: DeskCard, actions: DetailsActions, leave: (() -> Unit) -> Unit, onClose: () -> Unit, drafts: MutableMap<String, String>, modifier: Modifier) {
    // Drafts live outside the card: closing it, or the queue moving, never loses what was typed.
    val answerKey = c.key + "#answer"
    val contextKey = c.key + "#context"
    var asking by remember(c.key) { mutableStateOf(false) }
    val card = c.card
    val conn = c.connection
    val context = LocalContext.current
    val openUrl = actions.openUrl ?: { url: String -> Browser.open(context, url); Unit }
    val transcribe: Transcribe? = actions.transcribe?.let { t -> { audio, type, done -> t(c, audio, type, done) } }
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 16.dp, bottom = 16.dp).testTag("details-scroll"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val origin = Origins.of(card, conn.clientName)
        // What to decide comes first; what follows it needs no heading.
        Row(Modifier.fillMaxWidth()) {
            Text(inlineText(card.question), Modifier.weight(1f).semantics { heading() }.testTag("details-question"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (conn.supports(Actions.DECLINE)) CardMenu(onDecline = { leave { actions.decline(c) } })
        }
        // Who asks and what kind of answer, in one small line: the band above has the reference and the
        // urgency, and the rest of the origin is at the end of the card.
        val meta = listOfNotNull(Origins.front(card)?.takeIf { it != origin.short }, kindText(card.kind), if (card.overdue) "atrasado" else null)
        Text(buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)) { append(origin.head) }
            append(" · " + meta.joinToString(" · "))
        }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("card-meta"))
        card.contextRequest?.let { r ->
            // The person's own words: shown as typed. The answer to them is why the card is back.
            Section("Você pediu") { Text(r.text, style = MaterialTheme.typography.bodyMedium) }
            r.reply.text()?.let { Section("Resposta") { RichTextView(it, "context-reply", onLink = openUrl) } }
        }
        card.context.text()?.let {
            if (card.contextRequest != null) Section("Contexto") { RichTextView(it, "context", onLink = openUrl) }
            else Box(Modifier.padding(vertical = 4.dp)) { RichTextView(it, "context", onLink = openUrl) }
        }
        card.blocks.text()?.let { Section("Bloqueia") { RichTextView(it, "blocks", MaterialTheme.typography.bodySmall, onLink = openUrl) } }
        card.authorizes.text()?.let { Section("A resposta autoriza") { RichTextView(it, "authorizes", MaterialTheme.typography.bodySmall, onLink = openUrl) } }
        card.link?.let { l ->
            // The link itself opens in the browser: for an OpenPoet artifact that is the full page,
            // with its frame, its questions and comments, in the browser's own session. A protected
            // link can also be read without signing in, through a one-time read-only URL.
            OutlinedButton(onClick = { openUrl(l.url) }, modifier = Modifier.fillMaxWidth().testTag("open-link")) {
                Text("Abrir: ${l.label ?: "documento"}" + (l.readMinutes?.let { " (~$it min)" } ?: ""))
            }
            if (l.protected && conn.supports(Actions.OPEN_LINK)) {
                TextButton(onClick = { actions.openLink(c) }, modifier = Modifier.testTag("open-link-once")) {
                    Text("Ler sem login (só leitura, uma vez)", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        // The answers: every option is a button here (yes and no included); a card that takes text has the field.
        val answer = { o: CardOption -> leave { actions.answerOption(c, o.id) } }
        // Side by side only while both are a word or two: what a yes or a no leads to is never left out.
        if (card.kind == Kinds.YES_NO && card.options.size == 2 && card.options.all { it.consequence.text() == null && it.label.length <= 12 }) {
            // Which one is the no is known only by the contract's ids; with others they stay as sent, with no icon.
            val (a, b) = card.options
            val no = when { a.id == "no" || b.id == "yes" -> a; b.id == "no" || a.id == "yes" -> b; else -> null }
            val yes = when (no) { null -> null; a -> b; else -> a }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (o in if (no != null && yes != null) listOf(no, yes) else card.options) {
                    val icon = when { yes == null -> null; o === no -> Icons.Default.Close; else -> Icons.Default.Check }
                    YesNoButton(o, icon, filled = o.recommended || (o === yes && no?.recommended != true), Modifier.weight(1f), answer)
                }
            }
        } else card.options.forEach { OptionButton(it, answer) }
        // Free text is the default on every card (yes/no and choice included); a strict choice
        // (custom_answer false) only takes its options. The text goes as text, never as an option.
        if (card.takesText) {
            DraftEntry("answer", "answer-text", if (card.kind == Kinds.OPEN) "Resposta" else "Outra resposta (texto livre)", drafts, answerKey, transcribe,
                sendTag = "send-text", sendLabel = "Enviar texto") { t, audio -> leave { actions.answerText(c, t, audio) } }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (conn.supports(Actions.SKIP)) OutlinedButton(onClick = { leave { actions.skip(c) } }, modifier = Modifier.testTag("skip")) { Text("Pular") }
            if (conn.supports(Actions.SNOOZE)) {
                OutlinedButton(onClick = { leave { actions.snooze(c, 60) } }, modifier = Modifier.testTag("snooze-1h")) { Text("Adiar 1h") }
                OutlinedButton(onClick = { leave { actions.snooze(c, 240) } }, modifier = Modifier.testTag("snooze")) { Text("Adiar 4h") }
                OutlinedButton(onClick = { leave { actions.snooze(c, 1440) } }, modifier = Modifier.testTag("snooze-1d")) { Text("Amanhã") }
            }
            if (conn.supports(Actions.MARK)) OutlinedButton(onClick = { actions.mark(c) }, modifier = Modifier.testTag("mark")) {
                Text(if (card.important) "Tirar estrela" else "Estrela")
            }
            if (conn.supports(Actions.REQUEST_CONTEXT) && card.canRequestContext && card.status != States.AWAITING_CONTEXT) {
                OutlinedButton(onClick = { asking = !asking }, modifier = Modifier.testTag("ask-context")) { Text("Pedir contexto") }
            }
        }
        if (asking) {
            // Tapping "Pedir contexto" means writing: the field comes with the focus and the keyboard.
            DraftEntry("context", "context-text", "O que falta para decidir?", drafts, contextKey, transcribe,
                sendTag = "send-context", sendLabel = "Pedir", startFocused = true) { q, audio -> leave { actions.requestContext(c, q, audio) } }
        }
        // Where the card comes from, for whoever wants to look: its task, session and artifact, and a way there.
        if (origin.detail != null || card.origin?.url != null) Column(Modifier.fillMaxWidth().testTag("origin-block")) {
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            origin.detail?.let { Text(it, Modifier.testTag("origin-detail"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            card.origin?.url?.let { url ->
                TextButton(onClick = { openUrl(url) }, modifier = Modifier.testTag("open-origin"), contentPadding = PaddingValues(0.dp)) {
                    Text("Abrir a sessão no ${Origins.name(conn.clientName) ?: "cliente"}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onClose, modifier = Modifier.testTag("close-details")) { Text("Fechar") }
            actions.backToDesk?.let { back -> TextButton(onClick = { onClose(); back() }, modifier = Modifier.testTag("back-to-desk")) { Text("Voltar à mesa") } }
        }
    }
}

/** A field worth drawing, or null: a client may send it empty. */
private fun String?.text() = this?.takeIf { it.isNotBlank() }

/** One option: what it is and what it leads to. The recommended one says so and is the only filled button. */
@Composable
private fun OptionButton(o: CardOption, onAnswer: (CardOption) -> Unit) {
    val colors = if (o.recommended) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors()
    Button(onClick = { onAnswer(o) }, colors = colors, shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp), modifier = Modifier.fillMaxWidth().testTag("option-${o.id}")) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (o.recommended) Text("✓ Recomendada", style = MaterialTheme.typography.labelSmall)
            Text(inlineText(o.label), style = MaterialTheme.typography.titleSmall)
            // The whole button is one tap: its links are only text.
            o.consequence.text()?.let { RichTextView(it, "consequence-${o.id}", MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun YesNoButton(o: CardOption, icon: ImageVector?, filled: Boolean, modifier: Modifier, onAnswer: (CardOption) -> Unit) {
    val content: @Composable RowScope.() -> Unit = {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(6.dp))
        }
        Column {
            Text(inlineText(o.label))
            if (o.recommended) Text("Recomendada", style = MaterialTheme.typography.labelSmall)
        }
    }
    val tagged = modifier.testTag("option-${o.id}")
    if (filled) Button(onClick = { onAnswer(o) }, modifier = tagged, content = content)
    else OutlinedButton(onClick = { onAnswer(o) }, modifier = tagged, content = content)
}

/**
 * A text of the card kept in [drafts] until it is sent. A transcription joins
 * what is written and can be edited; the text then goes marked as from audio,
 * unless the field was emptied in between.
 */
@Composable
private fun DraftEntry(
    tag: String, fieldTag: String, label: String, drafts: MutableMap<String, String>, key: String, transcribe: Transcribe?,
    sendTag: String, sendLabel: String, startFocused: Boolean = false, onSend: (text: String, fromAudio: Boolean) -> Unit,
) {
    val audioKey = "$key#audio"
    val text = drafts[key].orEmpty()
    TextEntry(tag, fieldTag, label, text,
        onValue = { drafts[key] = it; if (it.isBlank()) drafts.remove(audioKey) },
        transcribe = transcribe,
        onSpoken = { drafts[key] = SpokenText.append(drafts[key].orEmpty(), it); drafts[audioKey] = "1" },
        startFocused = startFocused,
    ) { idle ->
        Button(onClick = {
            val audio = drafts.remove(audioKey) != null
            drafts.remove(key)
            onSend(text, audio)
        }, enabled = idle && text.isNotBlank(), modifier = Modifier.testTag(sendTag)) { Text(sendLabel) }
    }
}

/**
 * The card's discreet menu (⋮): "Excluir card" lives here, never among the
 * answers. Deleting asks first; the card then leaves the queue without an
 * answer, and its owner is told the person chose not to answer.
 */
@Composable
private fun CardMenu(onDecline: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.size(36.dp).testTag("card-menu")) {
            Icon(Icons.Default.MoreVert, contentDescription = "Mais opções")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Excluir card") }, onClick = { open = false; confirming = true }, modifier = Modifier.testTag("menu-decline"))
        }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            text = { Text("Excluir este card? Ele sai da fila sem resposta.") },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancelar") } },
            confirmButton = { TextButton(onClick = { confirming = false; onDecline() }) { Text("Excluir") } },
        )
    }
}

@Composable
private fun Section(title: String, body: @Composable () -> Unit) {
    Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title.uppercase(), Modifier.semantics { heading() }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        body()
    }
}

@Composable
private fun EmptyDesk() {
    val pop = remember { Animatable(0.6f) }
    LaunchedEffect(Unit) { pop.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessLow)) }
    val green = urgencyColor("week")
    Column(Modifier.fillMaxSize().testTag("empty"), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(88.dp).graphicsLayer { scaleX = pop.value; scaleY = pop.value; alpha = min(1f, (pop.value - 0.6f) * 2.5f) }
                .background(green.copy(alpha = 0.18f), CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Default.Check, contentDescription = null, tint = green, modifier = Modifier.size(44.dp)) }
        Spacer(Modifier.height(12.dp))
        Text("Tudo decidido", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text("Os novos cards aparecem aqui.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Grey cards with a sweep of light, only while the first queue has not arrived. */
@Composable
private fun LoadingCascade(cardHeight: Dp) {
    val shift by rememberInfiniteTransition(label = "loading")
        .animateFloat(-1f, 2f, infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart), label = "shift")
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().testTag("loading")) {
        repeat(3) { i ->
            Box(
                Modifier.zIndex(if (i == 0) 100f else i.toFloat()).fillMaxWidth().height(cardHeight)
                    .graphicsLayer { translationY = (if (i == 0) 0.dp else cardHeight + 12.dp + Strip * (i - 1)).toPx(); scaleX = 1f - 0.02f * i; scaleY = scaleX }
                    .cardSurface(colors.outlineVariant, cardColor(colors), 4.dp)
                    .drawBehind {
                        val w = size.width
                        drawRect(Brush.linearGradient(
                            listOf(Color.Transparent, colors.onSurface.copy(alpha = 0.06f), Color.Transparent),
                            start = Offset(w * shift, 0f), end = Offset(w * (shift + 0.6f), size.height)))
                    },
            ) {
                Column {
                    Box(Modifier.fillMaxWidth().height(Strip).background(colors.surfaceVariant))
                    Box(Modifier.padding(16.dp).fillMaxWidth(0.8f).height(14.dp).background(colors.surfaceVariant, RoundedCornerShape(7.dp)))
                    Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth(0.55f).height(14.dp).background(colors.surfaceVariant, RoundedCornerShape(7.dp)))
                }
            }
        }
    }
}
