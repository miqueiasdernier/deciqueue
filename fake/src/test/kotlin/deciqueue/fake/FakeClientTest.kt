package deciqueue.fake

import deciqueue.relay.RelayServer
import deciqueue.v1.Action
import deciqueue.v1.Actions
import deciqueue.v1.AppEngine
import deciqueue.v1.ConnectionStatus
import deciqueue.v1.MemoryStateStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The app engine and the reference client, through a real relay. */
class FakeClientTest {
    @Test
    fun `the app pairs with the fake client and every action is settled`() {
        val server = RelayServer().start()
        try {
            val app = AppEngine(MemoryStateStore())
            val c = app.newConnection(server.url)
            val client = FakeClient(c.link!!)
            client.start()
            app.sync(c.id)
            assertEquals(ConnectionStatus.ASKING, app.connection(c.id)!!.status)
            app.accept(c.id)
            assertEquals("f1", app.connection(c.id)!!.desk?.id)

            fun step() { client.poll(0); app.sync(c.id) }
            app.act(c.id, Action(cardId = "f1", action = Actions.ANSWER, optionId = "1", version = 1)); step()
            assertEquals("f2", app.connection(c.id)!!.desk?.id)
            app.act(c.id, Action(cardId = "f2", action = Actions.ANSWER, optionId = "yes", text = "and a text", version = 1)); step()
            assertEquals("invalid_value", app.state().notices.single().code) // never both (the D-33 lesson)
            app.dismissNotice(app.state().notices.single().opId)
            app.act(c.id, Action(cardId = "f2", action = Actions.SKIP, version = 1)); step()
            assertEquals("f3", app.connection(c.id)!!.desk?.id)
            app.act(c.id, Action(cardId = "f4", action = Actions.OPEN_LINK)); step()
            assertTrue(app.state().notices.single().url!!.startsWith("https://example.com/plan?once="))
            app.dismissNotice(app.state().notices.single().opId)
            // Free text is the default, yes/no included; it stays text, never option 1.
            app.act(c.id, Action(cardId = "f2", action = Actions.ANSWER, text = "Only after the tests pass", version = 2)); step()
            assertTrue(app.state().notices.isEmpty())
            // A strict choice (custom_answer false) refuses text.
            assertEquals(false, app.connection(c.id)!!.cards.getValue("f5").takesText)
            app.act(c.id, Action(cardId = "f5", action = Actions.ANSWER, text = "staging", version = 1)); step()
            assertEquals("invalid_value", app.state().notices.single().code)
            app.dismissNotice(app.state().notices.single().opId)
            // Deleting a card: it leaves the queue for good and the owner would be told.
            assertTrue(app.connection(c.id)!!.supports(Actions.DECLINE))
            app.act(c.id, Action(cardId = "f5", action = Actions.DECLINE, version = 1)); step()
            assertTrue(app.state().notices.isEmpty())
            assertEquals(listOf("f5"), client.declined)
            assertTrue("f5" !in app.connection(c.id)!!.cards)
            assertTrue("f5" !in app.connection(c.id)!!.ordered.map { it.id })
            assertEquals(listOf("answer f1 1 -> ok", "answer f2 yes -> invalid_value", "skip f2  -> ok", "open_link f4  -> ok",
                "answer f2 Only after the tests pass -> ok", "answer f5 staging -> invalid_value", "decline f5  -> ok"), client.log)

            app.remove(c.id)
            assertEquals(false, client.poll(0))
        } finally {
            server.stop()
        }
    }
}
