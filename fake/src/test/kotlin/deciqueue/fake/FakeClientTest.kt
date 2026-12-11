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
            assertEquals(listOf("answer f1 1 -> ok", "answer f2 yes -> invalid_value", "skip f2  -> ok", "open_link f4  -> ok"), client.log)

            app.remove(c.id)
            assertEquals(false, client.poll(0))
        } finally {
            server.stop()
        }
    }
}
