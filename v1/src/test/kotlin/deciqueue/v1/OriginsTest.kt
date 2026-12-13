package deciqueue.v1

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Origin lines on cards shaped like a client's (§4.2), and old cards without `origin`. */
class OriginsTest {
    private fun card(json: String) = V1Json.decodeFromString(Card.serializer(),
        """{"id":"c","ref":"D-1","question":"Q?","kind":"open","status":"open","version":1$json}""")

    @Test fun anAgentAsks() {
        val o = Origins.of(card(""","owner":"Bia","front":"Treino","origin":{"kind":"agent","agent":"Bia"}"""), "OpenPoet")
        assertEquals(OriginLines("Bia pergunta", null, "Bia"), o)
    }

    @Test fun anAgentOnASessionShowsTheProjectAndTheTask() {
        val o = Origins.of(card(""","origin":{"kind":"agent","agent":"Ana","project":"Loja","session":"Sessão de 12/12, 15:36","task":"Login DEV","label":"Task do cliente: login"}"""), "OpenPoet")
        assertEquals("Ana pergunta", o.head)
        assertEquals("Loja · Task: Login DEV · Task do cliente: login", o.detail)
        assertEquals("Ana", o.short)
    }

    @Test fun aSessionShowsItsProjectSessionAndArtifact() {
        val o = Origins.of(card(""","owner":"Site","origin":{"kind":"session","project":"Site","session":"Sessão de 12/12, 15:36","artifact":"Plano de publicação","url":"https://op.example.com/app/session/x"}"""), "OpenPoet")
        assertEquals(OriginLines("Site", "Sessão de 12/12, 15:36 · Artifact «Plano de publicação»", "Site"), o)
        val task = Origins.of(card(""","origin":{"kind":"session","project":"OpenPoet","task":"Recuperar turnos presos"}"""), "OpenPoet")
        assertEquals(OriginLines("OpenPoet", "Task: Recuperar turnos presos", "OpenPoet"), task)
    }

    @Test fun aPersonsCard() {
        assertEquals(OriginLines("Você", null, "Você"), Origins.of(card(""","origin":{"kind":"person"}"""), "OpenPoet"))
    }

    @Test fun anOldCardFallsBackAndNeverShowsAnId() {
        assertEquals(OriginLines("De: Vendas – App", null, "Vendas – App"),
            Origins.of(card(""","owner":"joao","front":"Vendas – App""""), "OpenPoet"))
        assertEquals(OriginLines("joao pergunta", null, "joao"), Origins.of(card(""","owner":"joao""""), "OpenPoet"))
        // The session id an old OpenPoet put in owner is never shown.
        assertEquals(OriginLines("OpenPoet", null, "OpenPoet"), Origins.of(card(""","owner":"ec7a2ff9-fd7d-4681-a47c-fe35c3bbebaf""""), "OpenPoet"))
        assertEquals(OriginLines("Cliente", null, "Cliente"), Origins.of(card(""), null))
        assertTrue(Origins.looksLikeId("ec7a2ff9-fd7d-4681-a47c-fe35c3bbebaf"))
        assertTrue(Origins.looksLikeId("d0f11af6ecf73ea7e68942c239188eaf"))
        assertFalse(Origins.looksLikeId("Ana"))
        assertFalse(Origins.looksLikeId("2026"))
    }
}
