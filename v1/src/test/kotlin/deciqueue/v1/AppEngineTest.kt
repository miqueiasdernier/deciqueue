package deciqueue.v1

import deciqueue.relay.RelayServer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The app side of contract v1 against a real relay and a scripted client. */
class AppEngineTest {
    private val server = RelayServer(localPush = true).start()
    private val store = MemoryStateStore()
    private val app = AppEngine(store)

    @AfterTest fun stop() = server.stop()

    /** A client that pasted the link: claims the mailbox and talks from the other side. */
    private class Client(link: ConnectionLink) {
        private val relay = RelayClient(link.relay)
        val side = MailboxSide(relay, link.mailbox, link.key, relay.claim(link.mailbox, link.pairing).clientToken, Seal.TO_CLIENT)
        private var cursor = 0L

        fun <T> send(type: String, serializer: kotlinx.serialization.KSerializer<T>, body: T) = side.send(Envelope.of(type, serializer, body))
        fun actions(): List<Action> {
            val (got, last) = side.receive(cursor); cursor = last
            return got.filter { it.type == Type.ACTION }.map { it.bodyAs(Action.serializer()) }
        }
    }

    private fun card(id: String, version: Long = 1, status: String = States.OPEN, kind: String = Kinds.CHOICE) = Card(
        id = id, ref = "D-$id", question = "Question $id?", kind = kind, status = status, version = version,
        options = listOf(CardOption("1", "Yes", recommended = true), CardOption("2", "No")),
    )

    private fun paired(): Pair<AppConnection, Client> {
        val c = app.newConnection(server.url)
        val client = Client(ConnectionLink.parse(c.link.toString())!!)
        client.send(Type.HELLO, Hello.serializer(), Hello("Test client", actions = Actions.optional))
        client.send(Type.CARD, Card.serializer(), card("a"))
        client.send(Type.CARD, Card.serializer(), card("b"))
        client.send(Type.QUEUE, Queue.serializer(), Queue(order = listOf("b", "a"), onDesk = "b"))
        app.sync(c.id)
        return c to client
    }

    @Test
    fun `a client is held until the person accepts it, then its cards show in its order`() {
        val (c, _) = paired()
        val asking = app.connection(c.id)!!
        assertEquals(ConnectionStatus.ASKING, asking.status)
        assertEquals("Test client", asking.clientName)
        assertTrue(asking.cards.isEmpty())
        assertEquals(3, asking.held.size)

        app.accept(c.id)
        val active = app.connection(c.id)!!
        assertEquals(ConnectionStatus.ACTIVE, active.status)
        assertEquals(listOf("b", "a"), active.ordered.map { it.id })
        assertEquals("b", active.desk?.id)
        assertNull(active.link) // the pairing code is forgotten once accepted
    }

    @Test
    fun `an answer leaves the desk, reaches the client and the result settles it`() {
        val (c, client) = paired()
        app.accept(c.id)
        val action = app.act(c.id, Action(cardId = "b", action = Actions.ANSWER, optionId = "1", version = 1))
        assertEquals("a", app.connection(c.id)!!.desk?.id)

        val got = client.actions().single()
        assertEquals("1", got.optionId)
        assertEquals(action.opId, got.opId)

        client.send(Type.RESULT, Result.serializer(), Result(got.opId, true, card = card("b", version = 2, status = States.ANSWERED)))
        client.send(Type.QUEUE, Queue.serializer(), Queue(order = listOf("a"), onDesk = "a"))
        app.sync(c.id)
        val after = app.connection(c.id)!!
        assertFalse("b" in after.cards)
        assertTrue(app.state().awaiting.isEmpty())
        assertTrue(app.state().notices.isEmpty())
    }

    @Test
    fun `a refused action brings the card back with a notice`() {
        val (c, client) = paired()
        app.accept(c.id)
        app.act(c.id, Action(cardId = "b", action = Actions.ANSWER, optionId = "1", version = 1))
        val op = client.actions().single().opId
        client.send(Type.RESULT, Result.serializer(), Result(op, false, error = ResultError("version_changed", "the card changed")))
        app.sync(c.id)
        assertEquals("b", app.connection(c.id)!!.desk?.id)
        assertEquals("version_changed", app.state().notices.single().code)
    }

    @Test
    fun `actions wait in the outbox while the relay is unreachable and survive an app restart`() {
        val (c, client) = paired()
        app.accept(c.id)
        server.stop()
        app.act(c.id, Action(cardId = "b", action = Actions.SNOOZE, minutes = 60, version = 1))
        assertEquals(1, app.state().outbox.size)

        // The app process restarts on the same state.
        val restarted = AppEngine(store)
        assertEquals(1, restarted.state().outbox.size)
        assertTrue("b" in restarted.connection(c.id)!!.hidden)
        assertTrue(client.side.mailbox.isNotEmpty())
    }

    @Test
    fun `open_link answers with a url notice, and presented is sent once per version`() {
        val (c, client) = paired()
        app.accept(c.id)
        val b = app.connection(c.id)!!.cards.getValue("b")
        app.presented(c.id, b)
        app.presented(c.id, b)
        app.act(c.id, Action(cardId = "b", action = Actions.OPEN_LINK))
        val got = client.actions()
        assertEquals(listOf(Actions.PRESENTED, Actions.OPEN_LINK), got.map { it.action })
        client.send(Type.RESULT, Result.serializer(), Result(got[0].opId, true))
        client.send(Type.RESULT, Result.serializer(), Result(got[1].opId, true, url = "https://client.example.com/t/once"))
        app.sync(c.id)
        val notice = app.state().notices.single()
        assertEquals("https://client.example.com/t/once", notice.url)
        assertEquals("b", app.connection(c.id)!!.desk?.id) // open_link does not take the card off the desk
    }

    @Test
    fun `an older card version is ignored, card_gone removes, goodbye ends`() {
        val (c, client) = paired()
        app.accept(c.id)
        client.send(Type.CARD, Card.serializer(), card("a", version = 3).copy(question = "v3"))
        client.send(Type.CARD, Card.serializer(), card("a", version = 2).copy(question = "v2"))
        client.send(Type.CARD_GONE, CardGone.serializer(), CardGone("b", "answered elsewhere"))
        app.sync(c.id)
        val now = app.connection(c.id)!!
        assertEquals("v3", now.cards.getValue("a").question)
        assertFalse("b" in now.cards)

        client.send(Type.GOODBYE, Goodbye.serializer(), Goodbye())
        app.sync(c.id)
        assertEquals(ConnectionStatus.ENDED, app.connection(c.id)!!.status)
    }

    @Test
    fun `declining deletes the mailbox, and a removed client sees it gone`() {
        val (c, client) = paired()
        app.remove(c.id)
        assertNull(app.connection(c.id))
        assertEquals(404, kotlin.runCatching { client.side.receive(0) }.exceptionOrNull().let { (it as RelayException).status })
    }

    @Test
    fun `presented asked twice at the same time is sent once`() {
        val (c, client) = paired()
        app.accept(c.id)
        val b = app.connection(c.id)!!.cards.getValue("b")
        val threads = List(4) { Thread { app.presented(c.id, b) } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(1, client.actions().count { it.action == Actions.PRESENTED })
    }

    @Test
    fun `the push endpoint reaches every mailbox once and the relay wakes the app`() {
        val (c, client) = paired()
        app.setPush("http://127.0.0.1:9/wake")
        val second = app.newConnection(server.url)
        assertEquals(setOf(c.id, second.id), app.state().pushRegistered.keys)
        app.registerPush() // nothing new to tell
        client.send(Type.CARD, Card.serializer(), card("z"))
        Thread.sleep(300)
        assertEquals(listOf("http://127.0.0.1:9/wake"), server.pushes)
    }

    @Test
    fun `a card waiting for context leaves the desk before the client's next queue`() {
        val (c, client) = paired()
        app.accept(c.id)
        app.act(c.id, Action(cardId = "b", action = Actions.REQUEST_CONTEXT, text = "Which one?", version = 1))
        val op = client.actions().single().opId
        // The result arrives alone, with the new version; the queue still lists b.
        client.send(Type.RESULT, Result.serializer(), Result(op, true, card = card("b", version = 2, status = States.AWAITING_CONTEXT)))
        app.sync(c.id)
        assertEquals("a", app.connection(c.id)!!.desk?.id)
        assertEquals(listOf("a"), app.connection(c.id)!!.ordered.map { it.id })
    }

    @Test
    fun `a skipped card does not flash back on the desk before the client's new queue`() {
        val (c, client) = paired()
        app.accept(c.id)
        app.act(c.id, Action(cardId = "b", action = Actions.SKIP, version = 1))
        val op = client.actions().single().opId
        // The client answers with the new version first; its new queue comes in a second message.
        client.send(Type.RESULT, Result.serializer(), Result(op, true, card = card("b", version = 2)))
        client.send(Type.CARD, Card.serializer(), card("b", version = 2))
        app.sync(c.id)
        assertEquals("a", app.connection(c.id)!!.desk?.id)
        client.send(Type.QUEUE, Queue.serializer(), Queue(order = listOf("a", "b"), onDesk = "a"))
        app.sync(c.id)
        assertEquals(listOf("a", "b"), app.connection(c.id)!!.ordered.map { it.id })
        assertEquals("a", app.connection(c.id)!!.desk?.id)
    }

    @Test
    fun `deleting a card takes it off the desk at once and the client's card_gone removes it`() {
        val (c, client) = paired()
        app.accept(c.id)
        app.act(c.id, Action(cardId = "b", action = Actions.DECLINE, version = 1))
        assertEquals("a", app.connection(c.id)!!.desk?.id)
        val got = client.actions().single()
        assertEquals(Actions.DECLINE, got.action)
        assertEquals(1L, got.version)

        client.send(Type.RESULT, Result.serializer(), Result(got.opId, true, card = card("b", version = 2, status = States.DECLINED)))
        client.send(Type.CARD_GONE, CardGone.serializer(), CardGone("b", "declined: deleted by the person in the app"))
        client.send(Type.QUEUE, Queue.serializer(), Queue(order = listOf("a"), onDesk = "a"))
        app.sync(c.id)
        val after = app.connection(c.id)!!
        assertFalse("b" in after.cards)
        assertEquals(listOf("a"), after.ordered.map { it.id })
        assertTrue(app.state().notices.isEmpty())
    }

    @Test
    fun `a refused delete brings the card back with a notice`() {
        val (c, client) = paired()
        app.accept(c.id)
        app.act(c.id, Action(cardId = "b", action = Actions.DECLINE, version = 1))
        val op = client.actions().single().opId
        client.send(Type.RESULT, Result.serializer(), Result(op, false, error = ResultError("already_answered", "answered elsewhere")))
        app.sync(c.id)
        assertEquals("b", app.connection(c.id)!!.desk?.id)
        assertEquals("already_answered", app.state().notices.single().code)
    }

    @Test
    fun `a client that does not offer decline cannot be asked to delete`() {
        val c = app.newConnection(server.url)
        val client = Client(ConnectionLink.parse(c.link.toString())!!)
        client.send(Type.HELLO, Hello.serializer(), Hello("Old client", actions = Actions.optional - Actions.DECLINE))
        client.send(Type.CARD, Card.serializer(), card("a"))
        app.sync(c.id)
        app.accept(c.id)
        assertFalse(app.connection(c.id)!!.supports(Actions.DECLINE))
        kotlin.test.assertFailsWith<IllegalArgumentException> { app.act(c.id, Action(cardId = "a", action = Actions.DECLINE, version = 1)) }
    }

    @Test
    fun `a text answer travels as text with no option`() {
        val (c, client) = paired()
        app.accept(c.id)
        app.act(c.id, Action(cardId = "b", action = Actions.ANSWER, text = "Neither: use purple", version = 1, fromAudio = false))
        val raw = client.side.receive(0).first.single { it.type == Type.ACTION }.body.toString()
        assertFalse("option_id" in raw, raw)
        assertTrue("\"text\":\"Neither: use purple\"" in raw, raw)
    }
}
