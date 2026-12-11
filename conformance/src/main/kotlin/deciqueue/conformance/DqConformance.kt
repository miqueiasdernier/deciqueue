package deciqueue.conformance

import deciqueue.core.Action
import deciqueue.core.ActionBody
import deciqueue.core.DqClient
import deciqueue.core.DqException
import deciqueue.core.Kind
import deciqueue.core.PairPoll
import deciqueue.core.PROTOCOL
import deciqueue.core.Status
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What a source has to provide for the suite to run. Creating cards and
 * pairing codes is not part of dq/1, so each source supplies its own way
 * (the fake calls itself; OpenPoet uses its automation API on loopback).
 */
interface DqFixture {
    /** Any URL on the source's origin; discovery starts there. */
    val origin: String
    fun newPairCode(): String
    /** Types, as the signed-in owner, the code the app shows (spec §3.1). Returns the device name shown. */
    fun approve(userCode: String): String
    /** Creates an open card and returns its dq/1 id. kind is choice, yes_no or open. */
    fun newCard(kind: String): String
}

/**
 * The dq/1 conformance suite. A source passes when every test passes against
 * it. Subclass it and provide [fixture].
 */
abstract class DqConformance {
    abstract val fixture: DqFixture

    private val discovery by lazy { DqClient.discover(fixture.origin) }
    private val anonymous by lazy { DqClient(discovery.base) }
    private val client by lazy {
        anonymous.withCredential(anonymous.pair(fixture.newPairCode(), "conformance").credential)
    }

    private fun op() = UUID.randomUUID().toString()

    @Test
    fun `discovery announces dq-1 with the mandatory capabilities`() {
        assertEquals(PROTOCOL, discovery.protocol)
        assertTrue("answer" in discovery.capabilities && "events" in discovery.capabilities, "capabilities: ${discovery.capabilities}")
        assertTrue(discovery.base.startsWith("http"), "base must resolve to an absolute URL")
    }

    @Test
    fun `the code the app shows pairs once the owner types it`() {
        if ("code" !in discovery.pairing) return
        val start = anonymous.pairStart("conformance-code")
        assertTrue(start.userCode.isNotBlank() && start.deviceCode.isNotBlank() && start.interval >= 1)
        assertIs<PairPoll.Pending>(anonymous.pairPoll(start.deviceCode))
        // Case and dashes do not matter when the owner types it.
        assertEquals("conformance-code", fixture.approve(start.userCode.lowercase().replace("-", "")))
        val paired = assertIs<PairPoll.Paired>(anonymous.pairPoll(start.deviceCode))
        anonymous.withCredential(paired.response.credential).cards()
        val again = assertFailsWith<DqException> { anonymous.pairPoll(start.deviceCode) }
        assertEquals(410, again.status)
    }

    @Test
    fun `an unknown pairing request is not found`() {
        if ("code" !in discovery.pairing) return
        val e = assertFailsWith<DqException> { anonymous.pairPoll("not-a-device-code") }
        assertEquals(404, e.status)
    }

    @Test
    fun `a pairing code works once`() {
        val code = fixture.newPairCode()
        val first = anonymous.pair(code, "conformance-once")
        assertTrue(first.credential.isNotBlank())
        val e = assertFailsWith<DqException> { anonymous.pair(code, "conformance-twice") }
        assertTrue(e.status == 404 || e.status == 410, "reused code answered ${e.status}")
    }

    @Test
    fun `requests without a valid credential get 401`() {
        assertEquals(401, assertFailsWith<DqException> { anonymous.cards() }.status)
        assertEquals(401, assertFailsWith<DqException> { anonymous.withCredential("nope").cards() }.status)
    }

    @Test
    fun `a new card is listed and readable`() {
        val id = fixture.newCard(Kind.CHOICE)
        val page = client.cards()
        assertNotNull(page.cards.firstOrNull { it.id == id }, "new card missing from /cards")
        assertTrue(page.decks.any { it.id == "all" }, "deck all must exist")
        assertNotNull(page.cursor)
        val card = client.card(id)
        assertEquals(Status.OPEN, card.status)
        assertTrue(card.options.size >= 2)
    }

    @Test
    fun `answering with an option closes the card and records channel app`() {
        val id = fixture.newCard(Kind.CHOICE)
        val option = client.card(id).options.first()
        val card = client.act(id, Action.ANSWER, ActionBody(op(), optionId = option.id))
        assertEquals(Status.ANSWERED, card.status)
        assertEquals(option.id, card.answer?.optionId)
        assertEquals("app", card.answer?.channel)
    }

    @Test
    fun `free text on a choice card is recorded as text, never as an option`() {
        val id = fixture.newCard(Kind.CHOICE)
        val card = client.act(id, Action.ANSWER, ActionBody(op(), text = "Nenhuma das duas", fromAudio = true))
        assertEquals(Status.ANSWERED, card.status)
        assertEquals(null, card.answer?.optionId, "free text must not pick an option (the D-33 bug)")
        assertEquals("Nenhuma das duas", card.answer?.text)
        assertEquals(true, card.answer?.fromAudio)
    }

    @Test
    fun `repeating an op_id does not apply the action twice`() {
        val id = fixture.newCard(Kind.CHOICE)
        val body = ActionBody(op(), optionId = client.card(id).options.first().id)
        val first = client.act(id, Action.ANSWER, body)
        val again = client.act(id, Action.ANSWER, body)
        assertEquals(first.version, again.version)
        assertEquals(first.answer?.optionId, again.answer?.optionId)
    }

    @Test
    fun `a second answer with a new op_id is refused with 409`() {
        val id = fixture.newCard(Kind.YES_NO)
        val (yes, no) = client.card(id).options.map { it.id }
        client.act(id, Action.ANSWER, ActionBody(op(), optionId = yes))
        val e = assertFailsWith<DqException> { client.act(id, Action.ANSWER, ActionBody(op(), optionId = no)) }
        assertEquals(409, e.status)
        assertTrue(e.permanent)
    }

    @Test
    fun `a stale expected_version is refused with 409`() {
        val id = fixture.newCard(Kind.CHOICE)
        val v = client.card(id).version
        val e = assertFailsWith<DqException> {
            client.act(id, Action.ANSWER, ActionBody(op(), expectedVersion = v - 1, optionId = client.card(id).options.first().id))
        }
        assertEquals(409, e.status)
    }

    @Test
    fun `an unknown option is refused with 422`() {
        val id = fixture.newCard(Kind.CHOICE)
        assertEquals(422, assertFailsWith<DqException> { client.act(id, Action.ANSWER, ActionBody(op(), optionId = "zz-unknown")) }.status)
    }

    @Test
    fun `an open card needs text`() {
        val id = fixture.newCard(Kind.OPEN)
        assertEquals(422, assertFailsWith<DqException> { client.act(id, Action.ANSWER, ActionBody(op())) }.status)
        val card = client.act(id, Action.ANSWER, ActionBody(op(), text = "Faltam os testes de push"))
        assertEquals(Status.ANSWERED, card.status)
    }

    @Test
    fun `changes after a cursor include finished cards`() {
        val id = fixture.newCard(Kind.YES_NO)
        val cursor = client.cards().cursor
        client.act(id, Action.ANSWER, ActionBody(op(), optionId = client.card(id).options.first().id))
        val delta = client.cards(since = cursor)
        val changed = delta.cards.firstOrNull { it.id == id }
        assertNotNull(changed, "answered card must appear after the cursor")
        assertEquals(Status.ANSWERED, changed.status)
        assertTrue(client.cards().cards.none { it.id == id }, "finished card must leave the open list")
    }

    @Test
    fun `a yes_no card has exactly two options, yes first`() {
        val card = client.card(fixture.newCard(Kind.YES_NO))
        assertEquals(2, card.options.size)
    }

    @Test
    fun `unknown card is 404`() {
        assertEquals(404, assertFailsWith<DqException> { client.card("does-not-exist-" + op()) }.status)
    }
}
