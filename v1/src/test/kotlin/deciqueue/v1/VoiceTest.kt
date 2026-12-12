package deciqueue.v1

import deciqueue.relay.RelayServer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VoiceGestureTest {
    private fun gesture() = VoiceGesture(lockDistance = 100f, cancelDistance = 150f)

    @Test
    fun `hold records and releasing sends`() {
        val g = gesture()
        g.press(1_000)
        assertEquals(VoiceGesture.Phase.HOLDING, g.phase)
        assertNull(g.move(-20f, -30f, 2_000))
        assertEquals(VoiceGesture.Outcome.Send(2_500), g.release(3_500))
        assertEquals(VoiceGesture.Phase.IDLE, g.phase)
    }

    @Test
    fun `a tap is too short to be an answer`() {
        val g = gesture()
        g.press(0)
        assertEquals(VoiceGesture.Outcome.TooShort, g.release(VoiceGesture.MIN_MILLIS - 1))
    }

    @Test
    fun `sliding aside cancels, either way, and nothing is sent after`() {
        for (dx in listOf(-150f, 150f)) {
            val g = gesture()
            g.press(0)
            assertNull(g.move(dx / 2, 0f, 1_000))
            assertEquals(0.5f, g.cancelProgress)
            assertEquals(VoiceGesture.Outcome.Cancelled, g.move(dx, 0f, 2_000))
            assertNull(g.release(3_000))
        }
    }

    @Test
    fun `sliding up locks, releasing then keeps recording, Enviar sends and Descartar drops`() {
        val g = gesture()
        g.press(0)
        assertNull(g.move(0f, -100f, 1_000))
        assertEquals(VoiceGesture.Phase.LOCKED, g.phase)
        assertNull(g.release(1_200))
        assertNull(g.move(-400f, 0f, 1_500)) // the finger is gone: no cancelling by sliding
        assertEquals(VoiceGesture.Phase.LOCKED, g.phase)
        assertEquals(VoiceGesture.Outcome.Send(9_000), g.send(9_000))

        g.press(10_000)
        g.move(0f, -120f, 11_000)
        assertEquals(VoiceGesture.Outcome.Cancelled, g.discard())
        assertNull(g.send(12_000))
    }

    @Test
    fun `at the limit the recording sends itself, held or locked`() {
        val g = gesture()
        g.press(0)
        assertNull(g.tick(VoiceGesture.MAX_MILLIS - 1))
        assertEquals(VoiceGesture.Outcome.Send(VoiceGesture.MAX_MILLIS), g.tick(VoiceGesture.MAX_MILLIS))
        g.press(0)
        g.move(0f, -100f, 10)
        assertEquals(VoiceGesture.Outcome.Send(VoiceGesture.MAX_MILLIS), g.tick(VoiceGesture.MAX_MILLIS + 50))
    }

    @Test
    fun `leaving the screen drops the recording`() {
        val g = gesture()
        assertNull(g.abort())
        g.press(0)
        assertEquals(VoiceGesture.Outcome.Cancelled, g.abort())
    }

    @Test
    fun `the clock reads minutes and seconds`() {
        assertEquals("0:00", VoiceGesture.clock(999))
        assertEquals("0:07", VoiceGesture.clock(7_400))
        assertEquals("1:42", VoiceGesture.clock(102_000))
    }
}

class AppTranscriptionTest {
    private val server = RelayServer(transcriber = { audio, _ -> "  resposta falada com ${audio.size} bytes \n" }).start()
    private val app = AppEngine(MemoryStateStore())

    @AfterTest fun stop() = server.stop()

    @Test
    fun `the app transcribes through the relay of the connection and sends the text marked from audio`() {
        val c = app.newConnection(server.url)
        val link = ConnectionLink.parse(c.link.toString())!!
        val relay = RelayClient(link.relay)
        val client = MailboxSide(relay, link.mailbox, link.key, relay.claim(link.mailbox, link.pairing).clientToken, Seal.TO_CLIENT)
        client.send(Envelope.of(Type.HELLO, Hello.serializer(), Hello("Test client", actions = Actions.optional)))
        client.send(Envelope.of(Type.CARD, Card.serializer(), Card(id = "a", ref = "D-a", question = "Q?", kind = Kinds.OPEN, status = States.OPEN, version = 1)))
        app.sync(c.id)
        app.accept(c.id)

        val text = app.transcribe(c.id, ByteArray(300), "audio/mp4")
        assertEquals("resposta falada com 300 bytes", text)
        app.act(c.id, Action(cardId = "a", action = Actions.ANSWER, text = text, version = 1, fromAudio = true))
        val got = client.receive(0).first.filter { it.type == Type.ACTION }.map { it.bodyAs(Action.serializer()) }.single()
        assertEquals(text, got.text)
        assertEquals(true, got.fromAudio)
    }
}
