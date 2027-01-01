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

    @Test fun aNameTheQuestionAlreadySaysIsNotSaidAgain() {
        val json = """{"id":"c","ref":"D-1","question":"«Plano da ação»: 2 decisões","kind":"open","status":"open","version":1,
            "origin":{"kind":"session","project":"Loja","task":"Fazer o plano","artifact":"Plano da Ação"}}"""
        assertEquals("Task: Fazer o plano", Origins.of(V1Json.decodeFromString(Card.serializer(), json), "OpenPoet").detail)
        // Only as words of their own: "API" is not in "capital".
        val agent = json.replace("\"kind\":\"session\"", "\"kind\":\"agent\",\"agent\":\"Ana\",\"session\":\"Plano da ação\"").replace("\"task\":\"Fazer o plano\",", "")
        assertEquals("Loja", Origins.of(V1Json.decodeFromString(Card.serializer(), agent), "OpenPoet").detail)
        val session = json.replace("\"task\":\"Fazer o plano\"", "\"session\":\"Plano da ação\"")
        assertEquals(null, Origins.of(V1Json.decodeFromString(Card.serializer(), session), "OpenPoet").detail)
        val alone = Origins.of(V1Json.decodeFromString(Card.serializer(), session.replace("\"project\":\"Loja\",", "").replace("«Plano da ação»: 2 decisões", "Plano da ação")), "OpenPoet")
        assertEquals(OriginLines("OpenPoet", null, "OpenPoet"), alone)
        assertEquals("Task: Fazer o plano", Origins.of(V1Json.decodeFromString(Card.serializer(), json.replace("\"artifact\"", "\"label\"")), "OpenPoet").detail)
        val same = """{"id":"c","ref":"D-1","question":"Publicar agora?","front":"Publicar agora?","owner":"Ana","kind":"open","status":"open","version":1}"""
        assertEquals("Ana pergunta", Origins.of(V1Json.decodeFromString(Card.serializer(), same), "OpenPoet").head)
        val part = json.replace("«Plano da ação»: 2 decisões", "Qual capital usar?").replace("Fazer o plano", "API")
        assertEquals("Task: API · Artifact «Plano da Ação»", Origins.of(V1Json.decodeFromString(Card.serializer(), part), "OpenPoet").detail)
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
