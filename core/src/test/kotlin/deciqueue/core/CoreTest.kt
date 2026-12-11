package deciqueue.core

import deciqueue.fake.FakeSource
import deciqueue.fake.NewCard
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PairLinkTest {
    @Test
    fun `parses a pairing link`() {
        val link = PairLink.parse("deciqueue://pair?base=https%3A%2F%2Fexample.com%2Fdq%2F1%2F&code=ABCD2345")
        assertEquals(PairLink("https://example.com/dq/1", "ABCD2345"), link)
    }

    @Test
    fun `refuses plain http outside loopback and foreign schemes`() {
        assertNull(PairLink.parse("deciqueue://pair?base=http%3A%2F%2Fexample.com%2Fdq%2F1&code=X"))
        assertNull(PairLink.parse("https://example.com/?base=x&code=y"))
        assertNull(PairLink.parse("deciqueue://pair?base=https%3A%2F%2Fexample.com"))
        assertNotNull(PairLink.parse("deciqueue://pair?base=http%3A%2F%2F127.0.0.1%3A8790%2Fdq%2F1&code=X"))
    }

    @Test
    fun `turns a typed address into an origin`() {
        assertEquals("https://example.com", PairLink.originOf(" example.com/ "))
        assertEquals("https://example.com:8443", PairLink.originOf("https://example.com:8443/app/x"))
        assertEquals("http://127.0.0.1:8790", PairLink.originOf("http://127.0.0.1:8790"))
        assertNull(PairLink.originOf("http://example.com"))
        assertNull(PairLink.originOf("exa mple.com"))
        assertNull(PairLink.originOf(""))
    }
}

class OutboxTest {
    private val fake = FakeSource().start()
    private val anon = DqClient(fake.base)
    private val client = anon.withCredential(anon.pair(fake.newPairCode().code, "test").credential)

    @Test
    fun `queued answer survives a restart and is sent once`() {
        val card = fake.addCard(NewCard("Sim ou não?", Kind.YES_NO))
        val store = MemoryOutboxStore()
        Outbox(store).enqueue("fake", card.id, Action.ANSWER) { copy(optionId = "yes") }

        val reloaded = Outbox(store)
        assertEquals(1, reloaded.pending().size)
        val results = reloaded.flush("fake", client)
        assertIs<FlushResult.Sent>(results.single())
        assertEquals(Status.ANSWERED, fake.cardById(card.id)!!.status)
        assertTrue(Outbox(store).pending().isEmpty())
    }

    @Test
    fun `network failure keeps the operation queued`() {
        val card = fake.addCard(NewCard("Sim ou não?", Kind.YES_NO))
        val dead = OkHttpClient.Builder().addInterceptor { throw IOException("offline") }.build()
        val offline = DqClient(fake.base, "x", dead)
        val outbox = Outbox(MemoryOutboxStore())
        outbox.enqueue("fake", card.id, Action.ANSWER) { copy(optionId = "no") }
        assertIs<FlushResult.Deferred>(outbox.flush("fake", offline).single())
        assertEquals(1, outbox.pending().single().attempts)
        assertIs<FlushResult.Sent>(outbox.flush("fake", client).single())
    }

    @Test
    fun `a refused operation is dropped, not retried forever`() {
        val card = fake.addCard(NewCard("Sim ou não?", Kind.YES_NO))
        client.act(card.id, Action.ANSWER, ActionBody("first", optionId = "yes"))
        val outbox = Outbox(MemoryOutboxStore())
        outbox.enqueue("fake", card.id, Action.ANSWER) { copy(optionId = "no") }
        val r = outbox.flush("fake", client).single()
        assertIs<FlushResult.Rejected>(r)
        assertEquals("already_answered", r.error.code)
        assertTrue(outbox.pending().isEmpty())
    }

    @Test
    fun `events stream sends changed cards with their cursor`() {
        val http = OkHttpClient()
        val cursor = client.cards().cursor!!
        val card = fake.addCard(NewCard("Evento?", Kind.YES_NO))
        val req = Request.Builder().url("${fake.base}/events?since=$cursor")
            .header("Authorization", "Bearer " + anon.pair(fake.newPairCode().code, "sse").credential).build()
        http.newCall(req).execute().use { resp ->
            val src = resp.body!!.source()
            val lines = generateSequence { src.readUtf8Line() }.takeWhile { it.isNotEmpty() }.toList()
            assertTrue(lines.any { it.startsWith("id: ") })
            assertTrue(lines.any { it == "event: card" })
            assertTrue(lines.any { it.startsWith("data: ") && it.contains(card.id) })
        }
    }
}
