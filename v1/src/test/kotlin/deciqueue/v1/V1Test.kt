package deciqueue.v1

import deciqueue.relay.RelayServer
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinkTest {
    @Test
    fun `a link round-trips and keeps its secrets after the hash`() {
        val (key, pairing) = ConnectionLink.newSecrets()
        val link = ConnectionLink("https://relay.example.com", "AbCdEfGhIjKlMnOp", key, pairing)
        val text = link.toString()
        assertTrue(text.startsWith("https://relay.example.com/c/AbCdEfGhIjKlMnOp#k="))
        assertEquals(link, ConnectionLink.parse(text))
    }

    @Test
    fun `refuses plain http outside loopback and malformed links`() {
        val (key, pairing) = ConnectionLink.newSecrets()
        val good = ConnectionLink("http://127.0.0.1:8791", "AbCdEfGhIjKlMnOp", key, pairing).toString()
        assertNotNull(ConnectionLink.parse(good))
        assertNull(ConnectionLink.parse(good.replace("127.0.0.1:8791", "example.com")))
        assertNull(ConnectionLink.parse(good.substringBefore('#')))
        assertNull(ConnectionLink.parse("https://example.com/x#k=abc&p=def"))
    }
}

class SealTest {
    @Test
    fun `opens only with the same key, mailbox and direction`() {
        val key = randomBytes(32)
        val sealed = Seal.seal(key, "box1", Seal.TO_APP, "hello")
        assertEquals("hello", Seal.open(key, "box1", Seal.TO_APP, sealed))
        assertNull(Seal.open(key, "box1", Seal.TO_CLIENT, sealed))
        assertNull(Seal.open(key, "box2", Seal.TO_APP, sealed))
        assertNull(Seal.open(randomBytes(32), "box1", Seal.TO_APP, sealed))
    }
}

class RelayTest {
    private val server = RelayServer(localPush = true).start()
    private val relay = RelayClient(server.url)

    private fun pair(): Triple<ConnectionLink, MailboxSide, MailboxSide> {
        val (key, pairing) = ConnectionLink.newSecrets()
        val created = relay.create(ConnectionLink(server.url, "placeholder00", key, pairing).pairingHash)
        val link = ConnectionLink(server.url, created.mailbox, key, pairing)
        val parsed = ConnectionLink.parse(link.toString())!!
        val claimed = relay.claim(parsed.mailbox, parsed.pairing)
        val app = MailboxSide(relay, link.mailbox, key, created.appToken, Seal.TO_APP)
        val client = MailboxSide(relay, parsed.mailbox, parsed.key, claimed.clientToken, Seal.TO_CLIENT)
        return Triple(link, app, client)
    }

    @Test
    fun `a pairing code claims once`() {
        val (link, _, _) = pair()
        val again = assertFailsWith<RelayException> { relay.claim(link.mailbox, link.pairing) }
        assertEquals(410, again.status)
        val (key, pairing) = ConnectionLink.newSecrets()
        val box = relay.create(ConnectionLink(server.url, "placeholder00", key, pairing).pairingHash).mailbox
        assertEquals(403, assertFailsWith<RelayException> { relay.claim(box, "wrong-pairing-code-xx") }.status)
    }

    @Test
    fun `messages flow both ways, encrypted, and are acknowledged`() {
        val (_, app, client) = pair()
        client.send(Envelope.of(Type.HELLO, Hello.serializer(), Hello("Test client")))
        val (got, last) = app.receive(0)
        assertEquals("Test client", got.single().bodyAs(Hello.serializer()).name)
        app.ack(last)
        assertTrue(app.receive(0).first.isEmpty())

        app.send(Envelope.of(Type.ACTION, Action.serializer(), Action(cardId = "c1", action = Actions.ANSWER, optionId = "1", version = 1)))
        val action = client.receive(0).first.single().bodyAs(Action.serializer())
        assertEquals("1", action.optionId)
    }

    @Test
    fun `a side cannot read or write the other side's direction`() {
        val (link, app, client) = pair()
        assertEquals(403, assertFailsWith<RelayException> { relay.read(link.mailbox, Seal.TO_APP, client.token, 0) }.status)
        assertEquals(403, assertFailsWith<RelayException> { relay.send(link.mailbox, Seal.TO_APP, app.token, "x") }.status)
        assertEquals(401, assertFailsWith<RelayException> { relay.read(link.mailbox, Seal.TO_APP, "nope", 0) }.status)
    }

    @Test
    fun `a waiting read returns when a message arrives`() {
        val (_, app, client) = pair()
        val start = System.currentTimeMillis()
        Thread { Thread.sleep(300); client.send(Envelope(type = "card_gone", body = JsonPrimitive("x"))) }.start()
        val (got, _) = app.receive(0, waitSeconds = 10)
        assertEquals(1, got.size)
        assertTrue(System.currentTimeMillis() - start < 5000)
    }

    @Test
    fun `push wakes the app without content, and delete ends the mailbox`() {
        val (link, app, client) = pair()
        relay.setPush(link.mailbox, app.token, "http://127.0.0.1:9/wake")
        client.send(Envelope(type = Type.QUEUE, body = JsonPrimitive("x")))
        Thread.sleep(300)
        assertEquals(listOf("http://127.0.0.1:9/wake"), server.pushes)
        relay.delete(link.mailbox, client.token)
        assertEquals(404, assertFailsWith<RelayException> { app.receive(0) }.status)
    }

    @Test
    fun `mailboxes and unread messages survive a restart of the relay`() {
        val file = kotlin.io.path.createTempFile("relay", ".db").toFile().also { it.deleteOnExit() }
        val first = RelayServer(database = file.path).start()
        val r1 = RelayClient(first.url)
        val (key, pairing) = ConnectionLink.newSecrets()
        val created = r1.create(ConnectionLink(first.url, "placeholder00", key, pairing).pairingHash)
        val claimed = r1.claim(created.mailbox, pairing)
        MailboxSide(r1, created.mailbox, key, claimed.clientToken, Seal.TO_CLIENT)
            .send(Envelope.of(Type.HELLO, Hello.serializer(), Hello("Kept")))
        first.stop()

        val second = RelayServer(database = file.path).start()
        try {
            val app = MailboxSide(RelayClient(second.url), created.mailbox, key, created.appToken, Seal.TO_APP)
            assertEquals("Kept", app.receive(0).first.single().bodyAs(Hello.serializer()).name)
            assertEquals(410, assertFailsWith<RelayException> { RelayClient(second.url).claim(created.mailbox, pairing) }.status)
        } finally {
            second.stop()
        }
    }

    @Test
    fun `every mailbox route but the claim answers 401 without a token`() {
        val (link, _, _) = pair()
        for (box in listOf(link.mailbox, "unknownmailbox00")) {
            for ((method, path) in listOf(
                "GET" to "to-app", "GET" to "to-client", "POST" to "to-app", "POST" to "to-client",
                "DELETE" to "to-app?through=9", "DELETE" to "to-client?through=9", "PUT" to "push", "DELETE" to "",
                "POST" to "transcribe",
            )) {
                val c = java.net.URI("${server.url}/v1/mailboxes/$box/$path".trimEnd('/')).toURL().openConnection() as java.net.HttpURLConnection
                c.requestMethod = method
                if (method != "GET" && method != "DELETE") { c.doOutput = true; c.outputStream.use { it.write("{}".toByteArray()) } }
                assertEquals(401, c.responseCode, "$method $box/$path")
            }
        }
    }

    @Test
    fun `push endpoints must be public https`() {
        val strict = RelayServer().start()
        try {
            val r = RelayClient(strict.url)
            val (key, pairing) = ConnectionLink.newSecrets()
            val created = r.create(ConnectionLink(strict.url, "placeholder00", key, pairing).pairingHash)
            for (bad in listOf("http://127.0.0.1:8081/x", "https://127.0.0.1/x", "https://10.1.2.3/x", "https://192.168.1.1/x", // publish-guard:allow (private test addresses)
                "https://169.254.169.254/x", "https://[::1]/x", "https://[fd00::1]/x", "https://user@example.com/x", "ftp://example.com/x")) {
                assertEquals(422, assertFailsWith<RelayException> { r.setPush(created.mailbox, created.appToken, bad) }.status, bad)
            }
        } finally {
            strict.stop()
        }
    }

    @Test
    fun `only allowed addresses may connect`() {
        val closed = RelayServer(allowFrom = setOf("192.0.2.1")).start()
        try {
            assertEquals(403, assertFailsWith<RelayException> { RelayClient(closed.url).create("abc") }.status)
        } finally {
            closed.stop()
        }
    }
}

class TranscriptionTest {
    private val heard = mutableListOf<Pair<Int, String>>()
    private var failing = false
    private val server = RelayServer(transcriber = { audio, type ->
        if (failing) throw java.io.IOException("down")
        heard += audio.size to type
        "texto falado"
    }).start()
    private val relay = RelayClient(server.url)

    private fun paired(): Pair<Created, Claimed> {
        val (key, pairing) = ConnectionLink.newSecrets()
        val created = relay.create(ConnectionLink(server.url, "placeholder00", key, pairing).pairingHash)
        return created to relay.claim(created.mailbox, pairing)
    }

    @Test
    fun `the app gets the text of its recording, and only the app of a paired mailbox may ask`() {
        val (created, claimed) = paired()
        assertEquals("texto falado", relay.transcribe(created.mailbox, created.appToken, ByteArray(2048) { 1 }, "audio/mp4"))
        assertEquals(listOf(2048 to "audio/mp4"), heard)
        assertEquals(403, assertFailsWith<RelayException> { relay.transcribe(created.mailbox, claimed.clientToken, ByteArray(10), "audio/mp4") }.status)

        val (key, pairing) = ConnectionLink.newSecrets()
        val unpaired = relay.create(ConnectionLink(server.url, "placeholder00", key, pairing).pairingHash)
        assertEquals(403, assertFailsWith<RelayException> { relay.transcribe(unpaired.mailbox, unpaired.appToken, ByteArray(10), "audio/mp4") }.status)
    }

    @Test
    fun `refuses what is not audio, too long or empty, and says when the service fails`() {
        val (created, _) = paired()
        val box = created.mailbox; val t = created.appToken
        assertEquals(415, assertFailsWith<RelayException> { relay.transcribe(box, t, ByteArray(10), "text/plain") }.status)
        assertEquals(413, assertFailsWith<RelayException> { relay.transcribe(box, t, ByteArray(RelayServer.MAX_AUDIO + 1), "audio/mp4") }.status)
        assertEquals(400, assertFailsWith<RelayException> { relay.transcribe(box, t, ByteArray(0), "audio/mp4") }.status)
        failing = true
        assertEquals("transcription_failed", assertFailsWith<RelayException> { relay.transcribe(box, t, ByteArray(10), "audio/mp4") }.code)
        assertTrue(heard.isEmpty())
    }

    @Test
    fun `at most an hour's quota per mailbox`() {
        val (created, _) = paired()
        repeat(RelayServer.TRANSCRIBE_PER_HOUR) { relay.transcribe(created.mailbox, created.appToken, ByteArray(4), "audio/mp4") }
        assertEquals(429, assertFailsWith<RelayException> { relay.transcribe(created.mailbox, created.appToken, ByteArray(4), "audio/mp4") }.status)
    }

    @Test
    fun `a relay without a transcription service says so`() {
        val plain = RelayServer().start()
        try {
            val r = RelayClient(plain.url)
            val (key, pairing) = ConnectionLink.newSecrets()
            val created = r.create(ConnectionLink(plain.url, "placeholder00", key, pairing).pairingHash)
            r.claim(created.mailbox, pairing)
            assertEquals("transcription_unavailable", assertFailsWith<RelayException> { r.transcribe(created.mailbox, created.appToken, ByteArray(4), "audio/mp4") }.code)
        } finally {
            plain.stop()
        }
    }

    @Test
    fun `the OpenAI-compatible service gets the key, the model, the language and the file`() {
        var auth: String? = null
        var body = ""
        val fake = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        fake.createContext("/v1/audio/transcriptions") { ex ->
            auth = ex.requestHeaders.getFirst("Authorization")
            body = ex.requestBody.readBytes().decodeToString()
            val out = """{"text":" olá mundo "}""".toByteArray()
            ex.sendResponseHeaders(200, out.size.toLong()); ex.responseBody.use { it.write(out) }
        }
        fake.start()
        try {
            val t = deciqueue.relay.OpenAiCompatibleTranscriber("http://127.0.0.1:${fake.address.port}/v1/audio/transcriptions", "chave-de-teste", "whisper-large-v3-turbo", "pt")
            assertEquals("olá mundo", t.transcribe("AUDIO".toByteArray(), "audio/mp4"))
            assertEquals("Bearer chave-de-teste", auth)
            assertTrue("name=\"model\"\r\n\r\nwhisper-large-v3-turbo" in body, body)
            assertTrue("name=\"language\"\r\n\r\npt" in body, body)
            assertTrue("filename=\"audio.m4a\"" in body && "AUDIO" in body, body)
        } finally {
            fake.stop(0)
        }
    }
}

/** Card fields and actions added after the first release (§4.2, §5). */
class ContractFieldsTest {
    @Test
    fun `custom_answer is true unless the client says false, and declined is final`() {
        val old = V1Json.decodeFromString(Card.serializer(), """{"id":"x","ref":"D-1","question":"Q?","kind":"yes_no","status":"open","version":1}""")
        kotlin.test.assertTrue(old.customAnswer)
        kotlin.test.assertTrue(old.takesText)
        val strict = V1Json.decodeFromString(Card.serializer(), """{"id":"x","ref":"D-1","question":"Q?","kind":"choice","status":"open","custom_answer":false,"version":1}""")
        kotlin.test.assertFalse(strict.takesText)
        kotlin.test.assertTrue(strict.copy(kind = Kinds.OPEN).takesText)
        kotlin.test.assertTrue(strict.copy(status = States.DECLINED).finished)
        kotlin.test.assertTrue(Actions.DECLINE in Actions.optional)
    }
}
