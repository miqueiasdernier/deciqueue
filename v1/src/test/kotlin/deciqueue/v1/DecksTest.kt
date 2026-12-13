package deciqueue.v1

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Deck membership on cards in the shape a client sends (§4.2, §4.4). */
class DecksTest {
    private val now = Instant.parse("2026-12-12T21:00:00Z")

    private fun card(json: String) = V1Json.decodeFromString(Card.serializer(),
        """{"id":"c","ref":"D-1","question":"Q?","kind":"open","status":"open","version":1,$json}""")

    private fun deck(id: String, label: String = id) = QueueDeck(id, label)

    @Test fun urgentIsDueNowOverdueOrDueWithinADay() {
        val urgent = deck(Decks.URGENT)
        assertTrue(Decks.contains(urgent, card(""""urgency":"now""""), now))
        assertTrue(Decks.contains(urgent, card(""""urgency":"today","overdue":true"""), now))
        assertTrue(Decks.contains(urgent, card(""""urgency":"today","due_at":"${now + Duration.ofHours(23)}""""), now))
        assertFalse(Decks.contains(urgent, card(""""urgency":"today","due_at":"${now + Duration.ofHours(25)}""""), now))
        assertFalse(Decks.contains(urgent, card(""""urgency":"today""""), now))
        assertFalse(Decks.contains(urgent, card(""""urgency":"today","due_at":"not a time""""), now))
    }

    @Test fun quickImportantAndAClientDeckByFront() {
        assertTrue(Decks.contains(deck(Decks.QUICK), card(""""effort":"quick""""), now))
        assertFalse(Decks.contains(deck(Decks.QUICK), card(""""effort":"medium""""), now))
        assertTrue(Decks.contains(deck(Decks.IMPORTANT), card(""""important":true"""), now))
        assertFalse(Decks.contains(deck(Decks.IMPORTANT), card(""""important":false"""), now))
        assertTrue(Decks.contains(deck("front:Treino", "Treino"), card(""""front":"Treino""""), now))
        assertFalse(Decks.contains(deck("front:Treino", "Treino"), card(""""front":"OpenPoet""""), now))
        assertFalse(Decks.contains(deck("mine", "Mine"), card(""""effort":"quick""""), now))
    }

    @Test fun standardCategoriesCombineClientDecksAddUpWithinTheirClient() {
        val quick = DeckFilter.Pick(deck(Decks.QUICK))
        val urgent = DeckFilter.Pick(deck(Decks.URGENT))
        val treino = DeckFilter.Pick(deck("front:Treino", "Treino"), "a")
        val poet = DeckFilter.Pick(deck("front:OpenPoet", "OpenPoet"), "a")
        val quickToday = card(""""effort":"quick","front":"Treino","due_at":"${now + Duration.ofHours(3)}"""")
        val quickLater = card(""""effort":"quick","front":"OpenPoet"""")
        val medium = card(""""effort":"medium","front":"Treino"""")

        assertTrue(DeckFilter().isAll)
        assertTrue(DeckFilter().matches("a", medium, now))
        val both = DeckFilter().toggle(quick).toggle(urgent)
        assertEquals(listOf(true, false, false), listOf(quickToday, quickLater, medium).map { both.matches("a", it, now) })
        assertEquals(setOf(quick), both.toggle(urgent).picks)

        val fronts = DeckFilter(setOf(treino, poet))
        assertEquals(listOf(true, true, true), listOf(quickToday, quickLater, medium).map { fronts.matches("a", it, now) })
        assertFalse(fronts.matches("b", medium, now), "a client deck filters only its own client")
        val treinoQuick = DeckFilter(setOf(treino, quick))
        assertEquals(listOf(true, false, false), listOf(quickToday, quickLater, medium).map { treinoQuick.matches("a", it, now) })
        assertTrue(DeckFilter(setOf(quick)).matches("b", quickLater, now), "a standard category applies to every client")
    }
}
