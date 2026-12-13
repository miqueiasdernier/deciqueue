package deciqueue.v1

import java.time.Duration
import java.time.Instant

/**
 * Deck membership read from the card fields (contract §4.4), so the app filters
 * the desk at once, on its own, whatever the client does with `open`.
 */
object Decks {
    const val ALL = "all"
    const val URGENT = "urgent"
    const val QUICK = "quick"
    const val IMPORTANT = "important"
    const val WAITING = "waiting"
    const val SKIPPED = "skipped"
    val STANDARD = listOf(ALL, URGENT, QUICK, IMPORTANT, WAITING, SKIPPED)

    /** A card due within this window counts as urgent. */
    val URGENT_WINDOW: Duration = Duration.ofHours(24)

    /**
     * Whether [card] belongs to [deck]. A standard deck reads the card fields; a
     * client's own deck holds the cards whose `front` is the deck's `label`.
     */
    fun contains(deck: QueueDeck, card: Card, now: Instant): Boolean = when (deck.id) {
        ALL -> true
        URGENT -> card.urgency == "now" || card.overdue || due(card)?.let { !it.isAfter(now + URGENT_WINDOW) } == true
        QUICK -> card.effort == "quick"
        IMPORTANT -> card.important
        WAITING -> card.status == States.SNOOZED || card.status == States.AWAITING_CONTEXT
        SKIPPED -> card.skipped
        else -> card.front != null && card.front == deck.label
    }

    private fun due(card: Card): Instant? = card.dueAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
}

/**
 * The categories the person picked: none is every card. Standard categories
 * combine (quick and urgent: the quick cards that are urgent); a client's own
 * decks (its fronts) add up among themselves, and only within that client.
 */
data class DeckFilter(val picks: Set<Pick> = emptySet()) {
    /** One picked deck: a standard one applies to every client; a client's own deck to that client only. */
    data class Pick(val deck: QueueDeck, val connectionId: String? = null) {
        val key: String get() = connectionId?.let { "$it/${deck.id}" } ?: deck.id
    }

    val isAll: Boolean get() = picks.isEmpty()

    fun toggle(p: Pick): DeckFilter =
        DeckFilter(if (picks.any { it.key == p.key }) picks.filterNot { it.key == p.key }.toSet() else picks + p)

    fun has(key: String) = picks.any { it.key == key }

    fun matches(connectionId: String, card: Card, now: Instant): Boolean {
        val (own, standard) = picks.partition { it.connectionId != null }
        if (!standard.all { Decks.contains(it.deck, card, now) }) return false
        return own.isEmpty() || own.any { it.connectionId == connectionId && Decks.contains(it.deck, card, now) }
    }
}
