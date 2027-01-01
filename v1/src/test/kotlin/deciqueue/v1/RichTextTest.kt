package deciqueue.v1

import deciqueue.v1.RichText.Item
import deciqueue.v1.RichText.Paragraph
import deciqueue.v1.RichText.Span
import java.lang.management.ManagementFactory
import kotlin.system.measureTimeMillis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RichTextTest {
    private fun inline(s: String) = RichText.inline(s)
    private fun List<Span>.text() = joinToString("") { it.text }

    /** Nothing is interpreted: no emphasis, no link, every character as sent (names may look like code). */
    private fun assertUntouched(s: String) {
        val spans = inline(s)
        assertEquals(s, spans.text())
        assertTrue(spans.none { it.bold || it.italic || it.link != null }, "$s -> $spans")
    }

    // Plain text, as clients have always sent it.

    @Test fun anOldPlainCardGetsParagraphsItemsAndNotes() {
        val b = RichText.blocks(
            "Plano «Loja nova»: escolhas antes da obra.\nDecisões pendentes:\n" +
                "• Qual busca usar? → recomendado: EMBEDDING_PROVIDER=exemplo\n• Que cor? → recomendado: Azul\n• Observações? (resposta em texto)\n" +
                "Abra o plano para ver as opções.",
        )
        assertEquals(6, b.size)
        assertFalse((b[0] as Paragraph).lead)
        assertTrue((b[1] as Paragraph).lead)
        val first = b[2] as Item
        assertEquals("•" to 0, first.marker to first.depth)
        assertEquals("Qual busca usar?", first.spans.text())
        assertEquals(listOf(Span("→ recomendado: "), Span("EMBEDDING_PROVIDER=exemplo", code = true)), first.note)
        assertEquals("→ recomendado: Azul", (b[3] as Item).note.text())
        assertEquals("Observações? (resposta em texto)", (b[4] as Item).spans.text())
        assertTrue((b[4] as Item).note.isEmpty())
        assertEquals("Abra o plano para ver as opções.", (b[5] as Paragraph).spans.text())
    }

    @Test fun aLineThatIsOnlyANoteIsSetApart() {
        val b = RichText.blocks("→ recomendado: Pelo *entregador*\n\nMais 1 decisão:\n- Que nome? → recomendado: O começo\n\nVai → sem rótulo")
        assertTrue((b[0] as Paragraph).note)
        assertEquals("→ recomendado: Pelo entregador", b[0].spans.text())
        assertTrue((b[1] as Paragraph).lead)
        assertEquals("→ recomendado: O começo", (b[2] as Item).note.text())
        assertFalse((b[3] as Paragraph).note)
    }

    @Test fun aWallOfTextIsBrokenBetweenSentencesAndKeepsEveryWord() {
        val wall = "O Dr. Silva pediu a versão v0.4.4 em 1.200 lojas (já testada. E aprovada.) na sexta. Ela custa R$ 1.500,00 por mês e «pode cair. Talvez» em janeiro. " +
            "Depois disso, `a.b. C` muda: **vale a pena. Sim** para todos. 2) Aos sábados, a padaria fecha cedo e o pão acaba bem antes do almoço. Falta decidir. O resto fica igual."
        val parts = RichText.blocks(wall).map { it.spans.text() }
        assertTrue(parts.size in 2..3, "$parts")
        assertEquals(wall.replace("`", "").replace("*", ""), parts.joinToString(" "))
        assertTrue(parts.all { it.length >= 60 && it.last() in ".!?" }, "$parts")
        assertEquals(1, RichText.blocks("Uma frase curta. Outra frase curta.").size)
        assertEquals(1, RichText.blocks("sem ponto ".repeat(60)).size)
    }

    @Test fun theOpeningsOfATextAreWholeSentencesAndItems() {
        assertEquals(listOf("→ recomendado: Sim", "→ recomendado: Sim\nMais 1 decisão:\n- Que cor? → recomendado: Azul",
            "→ recomendado: Sim\nMais 1 decisão:\n- Que cor? → recomendado: Azul\nAção pronta.", "→ recomendado: Sim\nMais 1 decisão:\n- Que cor? → recomendado: Azul\nAção pronta. Fim"),
            RichText.openings("→ recomendado: Sim\n\nMais 1 decisão:\n- Que cor? → recomendado: Azul\n\nAção pronta. Fim").toList())
        assertTrue(RichText.openings("").none() && RichText.openings(" \n").none())
        // Never half of a mark, nor an item without the line that continues it.
        assertEquals(listOf("**Pare. Continue.**", "**Pare. Continue.** ``A. B`` fim. Depois."), RichText.openings("**Pare. Continue.** ``A. B`` fim. Depois.").toList().let { listOf(it.first(), it.last()) })
        assertEquals(listOf("- Liberar o pagamento somente após a auditoria.", "- Liberar o pagamento somente após a auditoria.\nOutro."),
            RichText.openings("- Liberar o pagamento\n  somente após a auditoria.\n\nOutro.").toList())
        assertEquals(listOf("Responda:\n1. Posso usar a conta?", "Responda:\n1. Posso usar a conta? Ela é de teste.", "Responda:\n1. Posso usar a conta? Ela é de teste.\n   - Sim"),
            RichText.openings("Responda:\n1. Posso usar a conta? Ela é de teste.\n   - Sim").toList())
        assertEquals(listOf("- Publicar? → recomendado: Sim. Só no teste."), RichText.openings("- Publicar? → recomendado: Sim. Só no teste.").toList())
        assertEquals(listOf("- Publicar → recomendado: Sim. Só no teste."), RichText.openings("- Publicar → recomendado: Sim. Só no teste.").toList())
        val link = RichText.blocks("- [Publicar → recomendado: Sim](https://example.com)").single() as Item
        assertEquals("https://example.com", link.spans.first().link)
        assertTrue(link.note.isEmpty())
        assertEquals(listOf("→ recomendado: Usar a unidade C:"), RichText.openings("→ recomendado: Usar a unidade C:").toList())
        for (one in listOf("A empresa Exemplo S.A. NÃO autorizou.", "A Exemplo Ltda. NÃO autorizou.", "Execute `publicar! Agora` SOMENTE em teste.",
            "Posso publicar? (Só em homologação.)", "O aviso diz “1) Salve. 2) Feche” antes de sair.", "O texto (já testado. E aprovado.) está pronto.",
            "(O aviso diz “1) Salve. 2) Feche” antes de sair. Confirme.)", "(O aviso diz \"1) Salve. 2) Feche\" antes de sair. Confirme.)", "[O aviso «a] Um. B» fica. Fim.]",
            "Diga \"Pronto. Pode ir\" antes de sair.", "A opção “Publicar?” não envia nada.")) assertEquals(listOf(one), RichText.openings(one).toList())
        assertEquals("“Pagamento aprovado.”", RichText.openings("“Pagamento aprovado.” Depois confirme o endereço.").first())
        assertEquals("A entrega sai às 9:45.", RichText.openings("A entrega sai às 9:45. Quem recebe?").first())
        assertTrue((RichText.blocks("- O texto “A → destino: B” está correto?")[0] as Item).note.isEmpty())
        assertEquals("O prazo termina dia 15.", RichText.openings("O prazo termina dia 15. Depois disso, acaba.").first())
        assertEquals("- Onde? → recomendado: Unidade C:", RichText.openings("- Onde? → recomendado: Unidade C:\n- Outra").first())
        assertEquals("O custo é R$ 50.", RichText.openings("O custo é R$ 50. Depois disso, há outro.").first())
        assertEquals("**Escolha uma opção:**\n- Azul", RichText.openings("**Escolha uma opção:**\n- Azul").first())
        assertEquals("→ recomendado: Unidade C:", RichText.openings("→ recomendado: Unidade C:\n- Outra decisão").first())
        assertEquals("Pagamento aprovado.", RichText.openings("Pagamento aprovado.  A entrega depende do fornecedor.").first())
        assertEquals(listOf("100. Aprovar a contratação?"), RichText.openings("100. Aprovar a contratação?").toList())
        assertEquals(1, RichText.openings("A entrega será na Av. Paulista amanhã.").count())
        val bold = RichText.blocks("- **Ativar? → recomendado: Sim**").single() as Item
        assertEquals("Ativar? → recomendado: Sim", bold.spans.text() + bold.note.text())
        assertEquals(2, RichText.openings("a\n".repeat(2000)).take(2).count())
    }

    @Test fun aTextNeverStopsInsideAMarkOrABracket() {
        for (one in listOf("*Apagar tudo. Guardar nada.* Fim.", "``Rode a. B` depois. Pare.`` Fim.", "1) (uma nota. Outra nota.) Fim.",
            "**Apagar *tudo. Guardar* nada.** Fim.", "Veja (o item [a. B] e o c. D) hoje. Fim.")) {
            val end = one.length - " Fim.".length
            assertEquals(listOf(one.substring(0, end), one), RichText.openings(one).toList())
        }
        // A quote that does not end, or an inch mark, does not keep its bracket open.
        for (closed in listOf("(Leia “a. Bem.)", "(Leia “a. B) e “c”.", "(Mede 5\" ou mais. Muito) e diz \"ok\".", "(Diz “oi. Sim) tchau”."))
            assertEquals(closed, RichText.openings("$closed Depois confirme.").first())
        // Loose marks open nothing: the text is cut, listed and noted as without them.
        for (loose in listOf("Use *args no comando.", "*Sujeito a mudança.", "**Atenção: leia.", "Rode `make.", "Veja (o anexo.", "Diga \"sim."))
            assertEquals(loose, RichText.openings("$loose Depois confirme.").first())
        assertEquals(listOf("Use *args:", "um", "dois"), RichText.blocks("Use *args: • um • dois").map { it.spans.text() })
        assertEquals("→ recomendado: Sim", (RichText.blocks("- Usar *args? → recomendado: Sim").single() as Item).note.text())
        assertTrue(RichText.blocks("*Sujeito a mudança. " + "Uma frase de tamanho comum aqui. ".repeat(12)).size > 1)
        assertEquals("Custa 2 * 3.", RichText.openings("Custa 2 * 3. Depois muda.").first())
        assertEquals("a) Primeiro.", RichText.openings("Veja: a) Primeiro. Depois.").first().removePrefix("Veja: "))
    }

    @Test fun aBracketEndsAtItsOwnMark() {
        assertEquals("(Oi. Diz “a) tchau”.", RichText.openings("(Oi. Diz “a) tchau”. Veja (b).").first())
        assertEquals("[Oi. Diz “a] tchau”.", RichText.openings("[Oi. Diz “a] tchau”. Veja [b].").first())
        // Two brackets, each with a quoted "1)", are still whole.
        val both = "(Diz “1) Um. 2) Dois” aqui. Sim.) (Diz “1) Um. 2) Dois” ali. Sim.)"
        assertEquals(both, RichText.openings("$both Fim.").first())
        // A bracket left open inside a quote asks for nothing outside it, before or after the "1)".
        for (whole in listOf("(Diz “(a” e “1) Um. Dois” aqui. Sim.)", "(Diz “1) Um. Dois” e “(a” aqui. Sim.)", "(Diz “1) Um. B (a” aqui. Sim.)", "[Diz “[a” e “1] Um. Dois” aqui. Sim.]",
            "(Diz “«(a» e «1) Um. Dois»” aqui. Sim.)",
            "(Diz \"“\"x\"” 1) Um. Dois\" aqui.)", "(Diz \"“5\"” 1) Um. Dois\" aqui.)", "(Diz \"«“\"x\"”» 1) Um. Dois\" aqui.)", "(Diz “\"1) Um. Dois\" e” aqui. Sim.)", "(\"1) Um. Dois “oi\" tchau” aqui. Sim.)", "\"Diz “olá \"x\". Sim” agora.\"", "\"Diz “5\" ou mais. Sim” agora.\"", "\"Diz «olá \"x\". Sim» agora.\""))
            assertEquals(whole, RichText.openings("$whole Depois.").first())
        // In doubt the text stays together: here "1)" may well be the end of the bracket.
        assertEquals(1, RichText.openings("(Diz “oi. Sim) tchau”. Depois veja 1) aqui.").count())
    }

    @Test fun aQuoteMarkInCodeOrInInchesOpensNoQuote() {
        for (whole in listOf("(Use `\"` e \"1) Salve. 2) Feche\" agora. Confirme.)", "Use `\"` e diga \"Salve. Feche\" agora.", "Use ``a ` “`` e “1. Salve. Feche” agora.",
            "Mede 5\" e diz \"Salve. Feche\" agora.", "Mede 5\" (diz \"1) Salve. 2) Feche\" agora. Confirme.)",
            // A quote opens after any other mark, as it always did.
            "Diz:\"Salve. Feche\" agora.", "Diz —\"Salve. Feche\" agora.", "Use (`)` e. Bem) agora."))
            assertEquals(whole, RichText.openings("$whole Depois.").first())
    }

    @Test fun blankLinesAndCarriageReturnsOnlySeparate() {
        assertEquals(listOf("um", "dois", "três"), RichText.blocks("um\r\n\r\n\r\ndois\n   \ntrês\n").map { it.spans.text() })
        assertTrue(RichText.blocks(" \n\n").isEmpty())
    }

    @Test fun bulletsOnOneLineAreAListOnlyAfterAColon() {
        assertEquals(listOf("Faltam:", "a", "b c"), RichText.blocks("Faltam: • a • b c").map { it.spans.text() })
        assertFalse((RichText.blocks("Só **isto**:\n- a")[0] as Paragraph).lead)
        assertEquals(listOf("Ana • Loja • hoje"), RichText.blocks("Ana • Loja • hoje").map { it.spans.text() })
    }

    @Test fun aListInsideAQuoteOrABracketStaysInItsLine() {
        for (line in listOf("O aviso “Faltam: • a • b” some.", "(Faltam: • a • b)", "Diga \"Faltam: • a • b\" a todos."))
            assertEquals(listOf(line), RichText.blocks(line).map { it.spans.text() })
    }

    @Test fun aBulletInsideCodeALinkOrAMarkSplitsNoItem() {
        fun items(s: String) = RichText.blocks("Faltam: • a • $s • z").map { it.spans }
        for (one in listOf("`x • y`", "[x • y](https://example.com)", "**x • y**", "(x • y)", "“x • y”")) {
            val b = items(one)
            assertEquals(listOf("Faltam:", "a", one.replace(Regex("[`*\\[]|]\\(.*"), ""), "z"), b.map { it.text() })
        }
        assertTrue(items("`x • y`")[2].single().code && items("**x • y**")[2].single().bold)
        assertEquals("https://example.com", items("[x • y](https://example.com)")[2].single().link)
        // What does not close holds nothing.
        assertEquals(listOf("Faltam:", "a", "tela de 5\"", "*args", "(x", "z"), items("tela de 5\" • *args • (x").map { it.text() })
    }

    @Test fun anArrowThatIsNotALabelledNoteStaysInTheSentence() {
        val b = RichText.blocks("• mover dev → prod hoje\n• `a → b: c` fica").map { it as Item }
        assertEquals("mover dev → prod hoje", b[0].spans.text())
        assertEquals("a → b: c", b[1].spans.first().text)
        assertTrue(b.all { it.note.isEmpty() })
    }

    @Test fun looseMarksAreText() {
        listOf(
            "MAX_TOKENS e min_tokens", "__init__ e _privado_", "a_b_c/d_e_f.txt", "/srv/app_data/*_old/*.log", "*.go e *.ts",
            "src/*/a e lib/*/b", "**/*.kt", "*/5 * * * *", "2 * 3 * 4", "a*b*c", "*args e **kwargs", "5* e 4*", "SELECT * FROM t",
            "# não é título", "#123 e C#", "issue #4", "** solto", "*solto", "** a **", "`aberto", "[sem link]", "[x] feito (sim)", "1 < 2 > 0 & 3",
            """C:\tmp\*_a""", "~~riscado~~", "1. pergunta que começa com número", "- pergunta com traço", "****", "*", "",
        ).forEach(::assertUntouched)
    }

    @Test fun namesLookLikeCodeAndKeepEveryCharacter() {
        fun codes(s: String) = inline(s).also { assertEquals(s, it.text()) }.filter { it.code }.map { it.text }
        assertEquals(listOf("EMBEDDING_PROVIDER=openrouter"), codes("Usar EMBEDDING_PROVIDER=openrouter."))
        assertEquals(listOf("MAX_SIZE", "user_name"), codes("MAX_SIZE, depois user_name"))
        assertEquals(listOf("app_test.kt"), codes("em app_test.kt:"))
        assertEquals(emptyList(), codes("ação_é, dir/a_b/c, x@a_b, uma frase comum"))
    }

    // Markdown.

    @Test fun boldItalicAndCode() {
        assertEquals(
            listOf(Span("Usar "), Span("só isto", bold = true), Span(", "), Span("talvez", italic = true), Span(" ou "), Span("a*b_c", code = true), Span(".")),
            inline("Usar **só isto**, *talvez* ou `a*b_c`."),
        )
        assertEquals(listOf(Span("x", bold = true, italic = true)), inline("***x***"))
        assertEquals(listOf(Span("a ", bold = true), Span("b", bold = true, italic = true)), inline("**a *b***"))
        assertEquals(listOf(Span("a ", italic = true), Span("b", bold = true, italic = true), Span(" c", italic = true)), inline("*a **b** c*"))
        assertEquals(listOf(Span("a ` b", code = true)), inline("``a ` b``"))
        assertEquals(listOf(Span("src/*.go", bold = true)), inline("**src/*.go**"))
    }

    @Test fun nestedAndNumberedListsKeepTheirNumbers() {
        val b = RichText.blocks("- a\n  - b\n    * c\n- d\n\n3. três\n4) quatro\n(5) cinco\nb) letra").map { it as Item }
        assertEquals(listOf(0, 1, 2, 0, 0, 0, 0, 0), b.map { it.depth })
        assertEquals(listOf("•", "•", "•", "•", "3.", "4)", "(5)", "b)"), b.map { it.marker })
    }

    @Test fun anIndentedLineContinuesItsItem() {
        val b = RichText.blocks("- primeira parte\n  **segunda** parte\nfora")
        assertEquals("primeira parte segunda parte", b[0].spans.text())
        assertTrue(b[0].spans.any { it.bold })
        assertEquals("fora", (b[1] as Paragraph).spans.text())
    }

    @Test fun webLinksOpen() {
        assertEquals(listOf(Span("Veja "), Span("o plano", link = "https://example.com/a_(b)"), Span(".")), inline("Veja [o plano](https://example.com/a_(b))."))
        assertEquals(listOf(Span("("), Span("https://example.com/a_b", link = "https://example.com/a_b"), Span(").")), inline("(https://example.com/a_b)."))
        assertEquals("Ver o plano", RichText.plain("**Ver** [o plano](https://example.com)"))
    }

    @Test fun emphasisEndsWhereItIsShownToEnd() {
        fun items(s: String) = RichText.blocks(s).map { it.spans.text() }
        assertEquals(listOf("Faltam:", "a ***b", "c***", "d"), items("Faltam: • **a ***b** • c*** • d"))
        assertEquals(listOf("Faltam:", "a **b", "c**", "d"), items("Faltam: • ***a **b*** • c** • d"))
        assertEquals("**a ***b**.", RichText.openings("**a ***b**. Fim.*** Depois.").first())
        assertEquals("**a *b. C* d.** e *f. G*.", RichText.openings("**a *b. C* d.** e *f. G*. Depois.").first())
    }

    @Test fun anAddressAloneHoldsItsOwnMarks() {
        // The ")" ends the address, and with it the bracket.
        assertEquals("Veja (https://example.com/a)b.", RichText.openings("Veja (https://example.com/a)b. Fim.) Depois.").first())
        assertEquals("https://example.com/(**a.", RichText.openings("https://example.com/(**a. Fim.** Depois.").first())
        assertEquals(listOf("Faltam:", "https://example.com/(**a", "b**", "c"), RichText.blocks("Faltam: • https://example.com/(**a • b** • c").map { it.spans.text() })
        // Marks around an address still close after it.
        val url = "https://example.com/a"
        for (after in listOf("", ".", "—sim", ";depois", ")", " fim"))
            assertEquals(Span(url, bold = true, link = url), inline("**$url**$after").first())
        assertEquals("(Veja $url. Sim.)", RichText.openings("(Veja $url. Sim.) Depois.").first())
        // What is trimmed from the end of an address, as it always was.
        for ((sent, shown) in listOf("$url)))." to url, "$url(b)" to "$url(b)", "$url(b))" to "$url(b)", "$url(b).)" to "$url(b)", "$url*]’”" to url, "http://[2001:db8::1]])" to "http://[2001:db8::1]", "$url?b=(c" to "$url?b=(c", "$url/((b)))." to "$url/((b))"))
            assertEquals(Span(shown, link = shown), inline(sent).first())
    }

    @Test fun anAddressEndsWithTheEmphasisAroundIt() {
        val url = "https://example.com/a"
        for ((between, other) in listOf("**—" to "https://example.org", "**;(" to "https://example.org", "**—**" to "https://example.org**", "**, " to "https://example.org"))
            assertEquals(listOf(url, "https://example.org"), inline("**$url$between$other").mapNotNull { it.link }, "$between$other")
        assertEquals("**$url**;(Um. Dois.)", RichText.openings("**$url**;(Um. Dois.) Fim.").first())
        assertEquals("**$url**.b(**Um. Dois**.", RichText.openings("**$url**.b(**Um. Dois**. Fim.").first())
        for (glue in listOf("—", ";—", ".”—")) {
            val b = RichText.blocks("Faltam: • **$url**$glue**b • c** • d").map { it.spans }
            assertEquals(listOf("Faltam:", "$url${glue}b • c", "d"), b.map { it.text() })
        }
    }

    @Test fun emphasisClosesAfterAnAddressThatEndsInASlash() {
        for (url in listOf("https://example.com/", "http://example.com/a/", "HTTPS://example.com/a_(b)/")) {
            assertEquals(listOf(Span(url, bold = true, link = url)), inline("**$url**"))
            assertEquals(listOf(Span("Veja "), Span(url, italic = true, link = url), Span(" hoje")), inline("Veja *$url* hoje"))
            assertEquals(listOf(Span(url, bold = true, italic = true, link = url), Span(".")), inline("***$url***."))
            assertEquals(listOf("Faltam:", url, "Confirmar"), RichText.blocks("Faltam: • **$url** • **Confirmar**").map { it.spans.text() })
            assertEquals(listOf(Span(url, bold = true, link = url), Span(". Agora veja "), Span("isto", bold = true), Span(".")), inline("**$url**. Agora veja **isto**."))
            assertEquals("**$url**.", RichText.openings("**$url**. Agora veja **isto**.").first())
            // With more than the address inside, it may be a wildcard: nothing is taken from the text.
            for (doubt in listOf("**Abra $url**", "*Abra $url*", "**Abra *$url***")) assertEquals(listOf(Span(doubt.substringBefore(url)), Span(url, link = url), Span(doubt.substringAfter(url))), inline(doubt))
        }
        // A path is still text, also beside an address, and so are other schemes.
        for (path in listOf("**/tmp/**", "*Limpar /tmp/*", "**Limpar /srv/** e /tmp/**", "*Copiar s3://pasta/*", "*Limpar `https://a.b` /tmp/*")) assertTrue(inline(path).none { it.bold || it.italic }, path)
        for (path in listOf("*Abra https://example.com/a e limpe /tmp/*", "*Abra https://example.com/a—/tmp/*", "*Abra [x](https://example.com/)/tmp/*", "*Abra https://example.com/[x](https://example.com)/tmp/*")) assertTrue(inline(path).none { it.italic }, path)
    }

    @Test fun aWildcardOfAnAddressStaysInTheText() {
        fun links(s: String) = inline(s).mapNotNull { it.link }.distinct()
        // Not one character less, and the address opens what is written.
        for ((sent, links) in listOf(
            "*Permitir https://*.example.com*" to listOf(), "*Permitir https://a*.example.com*" to listOf(),
            "*Veja https://example.com/*.pdf*" to listOf("https://example.com/*.pdf"), "*https://example.com/*,https://example.org/*" to listOf("https://example.com/*,https://example.org/"), "*https://*.example.com*" to listOf(), "*https://example.com/*.pdf*" to listOf("https://example.com/*.pdf"),
            "*Veja https://example.com/a*.pdf*" to listOf("https://example.com/a*.pdf"), "*Veja https://example.com/a*.pdf" to listOf("https://example.com/a*.pdf"),
            "*Veja https://example.com/a*?b=1 e c*" to listOf("https://example.com/a*?b=1"),
            "*Permitir https://example.com/* e https://example.org/*" to listOf("https://example.com/", "https://example.org/"),
            "*https://example.com/* e https://example.org/*" to listOf("https://example.com/", "https://example.org/"),
            "**https://example.com/** e https://example.org/**" to listOf("https://example.com/", "https://example.org/"),
            "*Permitir https://example.com/a* e mais*" to listOf("https://example.com/a"), "*https://example.com/* e mais*" to listOf("https://example.com/"),
            "*Copie (https://example.com/*)/tmp*" to listOf("https://example.com/"), "*Copie (https://example.com)/tmp/* e confirme*" to listOf("https://example.com"),
            "**Copie (https://example.com)/tmp/**" to listOf("https://example.com"), "**Copie [https://example.com]/tmp/**" to listOf("https://example.com"),
            "**https://example.com)/tmp/**" to listOf("https://example.com"),
        )) {
            assertEquals(sent, inline(sent).text())
            assertEquals(links, links(sent), sent)
            assertTrue(inline(sent).none { it.bold || it.italic }, sent)
        }
        // Around a wildcard, the bold that closes for certain is bold, and keeps it.
        for (inner in listOf("Permitir https://*.example.com", "Veja https://example.com/*.pdf", "Veja https://example.com/**/*.js", "Copie (https://example.com)/tmp/** e confirme", "https://example.com/** e confirme", "https://example.com/**.js")) {
            assertEquals(inner, inline("**$inner**").also { spans -> assertTrue(spans.all { it.bold }, inner) }.text())
            assertEquals(listOf("Faltam:", inner, "b"), RichText.blocks("Faltam: • **$inner** • **b**").map { it.spans.text() })
        }
        assertEquals(listOf("Faltam:", "*Veja https://example.com/*.pdf*", "b"), RichText.blocks("Faltam: • *Veja https://example.com/*.pdf* • *b*").map { it.spans.text() })
        // The bold in doubt does not take the one that comes after it, nor the item it is in.
        for (first in listOf("Abra https://example.com/", "Limpar /tmp/", "Copie (https://example.com)/tmp/")) {
            assertEquals(listOf("Faltam:", "**$first**", "b", "c"), RichText.blocks("Faltam: • **$first** • **b** • **c**").map { it.spans.text() })
            assertEquals(listOf("b", "c"), inline("**$first** e **b** e **c**").filter { it.bold }.map { it.text })
            assertEquals("**$first**.", RichText.openings("**$first**. Veja **b**.").first())
        }
        // One asterisk ahead closes no bold.
        assertEquals(listOf("Faltam:", "https://example.com/", "/tmp/*", "b"), RichText.blocks("Faltam: • **https://example.com/** • /tmp/* • **b**").map { it.spans.text() })
        // What closes for certain still does, also when another mark comes after.
        val url = "https://example.com/a"
        for (after in listOf("", ".", ").", " e *b*", " e **b**", ": b", ";b", "—b", " e `c*`", " e [c*](https://example.org)")) assertEquals(Span(url, italic = true, link = url), inline("*$url*$after").first(), after)
        for (after in listOf(",b", ":b", ".b")) assertEquals(Span(url, bold = true, link = url), inline("**$url**$after").first(), after)
    }

    @Test fun twoAddressesWithMarksAreTwoLinks() {
        for (mark in listOf("**", "*")) for (end in listOf("a", "", "a_(b)", "a_(b)/")) {
            val (one, two) = listOf("https://example.com/$end", "https://example.org/$end")
            for (between in listOf(" ", ", ", ",", "–", " – ", "—", "(", ") (", ")", "[", "] [", "]", ";", ":", ";(")) {
                val sent = "$mark$one$mark$between$mark$two$mark"
                val spans = inline(sent)
                assertEquals(listOf(one, two), spans.mapNotNull { it.link }, sent)
                assertEquals(sent.replace("*", ""), spans.text().replace("*", ""))
                // Both are whole marks where the second may open.
                if (between in listOf(" ", ", ", "–", " – ", "—", ") (", "] [")) assertEquals(listOf(Span(one, bold = mark == "**", italic = mark == "*", link = one), Span(between), Span(two, bold = mark == "**", italic = mark == "*", link = two)), spans)
            }
            for (between in listOf("–", ",", ";(", "(", "-")) for (before in listOf("", "Veja ")) {
                // The second opens only after what an address may come after.
                val links = if (between in listOf(",", "-")) listOf(one) else listOf(one, two)
                assertEquals(links, inline("$mark$before$one$mark$between$two").mapNotNull { it.link }, "$mark$before$one$mark$between$two")
            }
        }
    }

    /** Every way an address, a mark and a wildcard meet: what is sent, what is seen, and where each address goes. */
    @Test fun whereAnAddressEnds() {
        val one = "https://example.com"
        val two = "https://example.org/b"
        // The end of an address does not say whether what comes after is a mark: any address, any mark.
        for (mark in listOf("*", "**", "***")) for (end in listOf("/a", "/a_(b)", "/c++", "/100%25", "/file?id=YQ==", "/s?q=", "/s?q=a&b=1", "/a#", "/", "/a/")) {
            val url = one + end
            val path = mark == "*" && end.endsWith("/")
            for (glue in listOf("–", "—", ", ", " – ", ",", ":", ";", "+", "-", "&", "=", "(", ")", "] [")) assertEquals(listOf(url, two), inline("$mark$url$mark$glue$mark$two$mark").mapNotNull { it.link }, "$mark$url$mark$glue$mark$two$mark")
            for (glue in listOf("–", "—", ",", ":", ";", ".", "!", " – ", ": ")) {
                val sent = "$mark$url$mark$glue${mark}Ajuda do projeto$mark"
                val spans = inline(sent)
                // A lone "*" after a "/", or before a ".", is a wildcard: all of it stays in sight.
                if (mark == "*" && (path && glue in listOf("–", ",", ":", ";", ".", "!") || glue == ".")) { assertEquals(sent, spans.text()); continue }
                assertEquals(listOf(url), spans.mapNotNull { it.link }, sent)
                assertEquals(sent.replace("*", ""), spans.text().replace("*", ""), sent)
                assertTrue(spans.first().let { it.text == url && (it.bold || it.italic) }, sent)
            }
            // Alone, or in a sentence.
            for (after in listOf("", ".", ", e", " e fim", ")", ": veja")) assertEquals(Span(url, bold = mark != "*", italic = mark != "**", link = url), inline("$mark$url$mark$after").first(), "$mark$url$mark$after")
        }
        // Without a mark open before it, every "*" is of the address.
        for (url in listOf("*", "**", "a*", "*.pdf", "*.*js", "**/*.js", "s?q=*", "s?q=*&b=*", "s?q=*+$two", "s?q=*,$two", "s?q=a*,*$two", "*–**$two", "*:$two").map { "$one/$it" })
            for (before in listOf("", "Veja ", "(", "*isto* e ", "**isto**: ")) {
                assertEquals(before.replace("*", "") + url, inline(before + url).text())
                assertEquals(url.trimEnd('*'), inline(before + url).last { it.link != null }.link)
            }
    }

    /** Texts as the cards have them. */
    @Test fun textsOfCards() {
        for ((sent, links) in listOf(
            "Veja o PR: https://example.com/org/repo/pull/12 (aprovado)." to listOf("https://example.com/org/repo/pull/12"),
            "**Teste:** abra https://example.com/app/artifact/0a1b2c3d, depois **confirme**." to listOf("https://example.com/app/artifact/0a1b2c3d"),
            "Libero o acesso a **https://example.com/**, **https://example.org/** e `https://*.example.net`?" to listOf("https://example.com/", "https://example.org/"),
            "Baixar **https://example.com/file?id=YQ==**–**https://example.org/b**" to listOf("https://example.com/file?id=YQ==", "https://example.org/b"),
            "Regra: https://example.com/api/*, https://example.com/static/** e *.example.org" to listOf("https://example.com/api/", "https://example.com/static/"),
            "Buscar em https://example.com/search?q=*+https://example.org/a agora" to listOf("https://example.com/search?q=*+https://example.org/a"),
            "Links: • **[Plano](https://example.com/p)** • https://example.org/a_(b) • *https://example.com/c*" to listOf("https://example.com/p", "https://example.org/a_(b)", "https://example.com/c"),
        )) {
            assertEquals(links, inline(sent).mapNotNull { it.link }, sent)
            assertEquals(links, RichText.blocks(sent).flatMap { it.spans }.mapNotNull { it.link }, sent)
        }
    }

    @Test fun anAddressWithAnotherInItIsOne() {
        val other = "https://example.org/a"
        val twice = listOf("*,*", "*:*", "*+*", "**-**", "a*,*", "*b*–*") // with the same mark before them, they are marks
        for (address in listOf("https://example.com/*/a?b=https://example.org") + listOf("*", "**", "a*").flatMap { star ->
            listOf("+", "%20", "&u=", "/", "", ",", ":", ";", "-", ".", "_", "=", "~", "@", "$").map { "https://example.com/search?q=$star$it$other" }
        } + twice.map { "https://example.com/search?q=$it$other" } + listOf("https://example.com/*,$other", "https://example.com/a*:$other")) {
            assertEquals(listOf(address), inline(address).mapNotNull { it.link })
            assertEquals("Veja $address agora", inline("Veja $address agora").text())
            // Nor do marks around it change where it goes.
            if ("q=a*" !in address && "/a*:" !in address && twice.none { it in address }) for (mark in listOf("*", "**", "***")) {
                val spans = inline("$mark$address$mark")
                assertEquals(listOf(address), spans.mapNotNull { it.link }.distinct(), "$mark$address$mark")
                assertTrue(spans.text() in listOf(address, "$mark$address$mark"), spans.text())
            }
        }
    }

    @Test fun aSecondWildcardIsNoMark() {
        for (address in listOf("*.*js", "*.*", "a*.*js", "*,*js", "*:*b", "*!*b", "*?*b", "*)*b", "*]*b", "*}*b", "*;*b", "*–*b", "*-*b", "*(*b", "*'*b", "*.a*b", "*?a=*b", "?q=*,b").map { "https://example.com/$it" })
            for (before in listOf("", "Veja ")) for (after in listOf("", " e *b*", " e **b**", ".")) {
                val sent = "*$before$address*$after"
                val plain = inline(address).mapNotNull { it.link }
                assertEquals(plain, inline(sent).mapNotNull { it.link }, sent)
                assertTrue(inline(sent).text().startsWith("*$before$address*") || inline(sent).text().startsWith("$before$address"), sent)
            }
        assertEquals(listOf("https://example.com/*.*js"), inline("*https://example.com/*.*js*").mapNotNull { it.link })
        assertEquals("*https://example.com/*.*js*", inline("*https://example.com/*.*js*").text())
        // Two "**" and a word are two marks, and the first closes.
        assertEquals(Span("https://example.com/", bold = true, link = "https://example.com/"), inline("**https://example.com/**.**js**").first())
    }

    /** The time of the processor for this thread, or the clock where there is none: a time never read is no 0 ms. */
    private fun nanos(): Long {
        val threads = ManagementFactory.getThreadMXBean()
        val cpu = if (threads.isCurrentThreadCpuTimeSupported && threads.isThreadCpuTimeEnabled) threads.currentThreadCpuTime else -1
        return if (cpu >= 0) cpu else System.nanoTime()
    }

    @Test fun theTimeIsMeasuredWithoutTheProcessorsClock() {
        val threads = ManagementFactory.getThreadMXBean()
        val enabled = threads.isThreadCpuTimeEnabled
        try {
            for (on in listOf(true, false)) {
                threads.isThreadCpuTimeEnabled = on
                val start = nanos()
                val until = System.nanoTime() + 60_000_000
                while (System.nanoTime() < until) Unit
                assertTrue(nanos() > start, "enabled: $on")
            }
        } finally { threads.isThreadCpuTimeEnabled = enabled }
    }

    @Test fun anAddressEndsAtALooseSquareBracket() {
        val url = "https://example.com/x"
        assertEquals(listOf(Span("Veja ["), Span(url, link = url), Span("](nota)")), inline("Veja [$url](nota)"))
        assertEquals(listOf(Span("["), Span(url, link = url), Span("]b.")), inline("[$url]b."))
        assertEquals("http://[2001:db8::1]:80/x", inline("[http://[2001:db8::1]:80/x]b")[1].link)
    }

    @Test fun anAddressEndsBeforeTheTextGluedToIt() {
        val url = "https://example.com/a"
        for (after in listOf("—sim.", ")—sim.", ");b", ")b", "”—sim.", "“b”", ".—sim.", ").”"))
            assertEquals(listOf(Span("Veja "), Span(url, link = url), Span(after)), inline("Veja $url$after"))
        assertEquals("(Veja. Abra $url)—sim.", RichText.openings("(Veja. Abra $url)—sim. Fim.").first())
        assertEquals("“Veja. Abra $url”—sim.", RichText.openings("“Veja. Abra $url”—sim. Fim.").first())
        for (whole in listOf("${url}_(b)", "${url}_(b)/c-d", "$url?b=1&c=(d)#e", "$url–b")) assertEquals(Span(whole, link = whole), inline("$whole.").first())
    }

    @Test fun aTextOverTheLimitIsNotDividedInLists() {
        val long = "Faltam: • a • b " + "x".repeat(RichText.MAX_CHARS)
        assertEquals(listOf(long), RichText.blocks(long).map { it.spans.text() })
        val huge = "Faltam: • " + "{http://".repeat(10_000) + ")".repeat(20_000)
        assertTrue(measureTimeMillis { RichText.blocks(huge) } < 2_000)
    }

    @Test fun aLooseMarkInALabelLeavesTheRestAsItIs() {
        // With the loose backtick or without it, the rest of the line looks the same.
        for (line in listOf("**a** [x ~y](https://example.com) **b** `", "**a [x ~y](https://example.com) **b** `", "*a [x **y ~z](https://example.com) **b** ` c**",
            "**Veja [erro ~404](https://example.com) agora** em `prod`", "*Veja [erro ~404](https://example.com) agora* em `prod`", "[x ~y](https://example.com) e [z ~w](https://example.com) `c`"))
            assertEquals(inline(line).map { it.copy(text = it.text.replace('~', '`')) }, inline(line.replace('~', '`')))
        assertEquals(listOf(Span("Veja ", bold = true), Span("erro `404", bold = true, link = "https://example.com"), Span(" agora", bold = true), Span(" em "), Span("prod", code = true)),
            inline("**Veja [erro `404](https://example.com) agora** em `prod`"))
        assertEquals(listOf("b"), inline("*a [x **y `z](https://example.com) **b** ` c**").filter { it.bold }.map { it.text })
        assertEquals(listOf("Faltam:", "a `b", "c"), RichText.blocks("Faltam: • [a `b](https://example.com) • `c`").map { it.spans.text() })
        assertEquals("Veja [a `b](https://example.com).", RichText.openings("Veja [a `b](https://example.com). Depois `c`.").first())
        // Code that started before the link is still code.
        assertEquals(listOf(Span("a [x ", code = true), Span("y](")), inline("`a [x `y](https://example.com)").take(2))
    }

    @Test fun noCharacterOfALabelOrACodeIsLost() {
        assertEquals("Veja [a] texto](https://example.com)", inline("Veja [a] texto](https://example.com)").text())
        assertEquals(listOf(Span("a]", code = true, link = "https://example.com")), inline("[`a]`](https://example.com)"))
        assertEquals(listOf(Span("a]", code = true, link = "https://example.com")), inline("[``a]``](https://example.com)"))
        assertEquals("Veja [a `b] c](https://example.com)", inline("Veja [a `b] ``c``](https://example.com)").text())
        assertEquals(listOf(Span("   ", code = true)), inline("``   ``"))
        assertEquals(listOf(Span("a", code = true)), inline("`` a ``"))
        val note = RichText.blocks("→ recomendado: Unidade C:\n- Outra decisão")[0] as Paragraph
        assertTrue(note.note && !note.lead)
    }

    // Hostile text.

    @Test fun onlyWebAddressesBecomeLinks() {
        listOf(
            "[x](javascript:alert(1))", "[x](intent://a#Intent;end)", "[x](file:///etc/hosts)", "[x](data:text/html,a)", "[x](/app/a)",
            "[x](content://a/b)", "javascript:https://example.com", "[x](https://)", "[x](https://user@example.com)", "https://example.org@example.com/", "tel:123",
        ).forEach(::assertUntouched)
    }

    @Test fun htmlAndImagesAreText() {
        listOf("<b>x</b><script>alert(1)</script>", "<a href='x'>y</a>", "&lt;b&gt;", "<!-- x -->").forEach(::assertUntouched)
        val image = inline("![foto](https://example.com/a.png)")
        assertEquals("![foto](https://example.com/a.png)", image.text())
        assertTrue(image.none { it.link != null && it.text == "foto" })
    }

    @Test fun aLabelPosingAsAnotherSiteShowsTheRealOne() {
        assertEquals("www.example.org (example.com)", inline("[www.example.org](https://example.com/x)").text())
        assertEquals("**https://example.org** x".replace("*", "").replace(" x", " (example.com)"), inline("[**https://example.org**](https://example.com)").text())
        assertEquals("example.com/x", inline("[example.com/x](https://www.example.com/x)").text())
    }

    @Test fun aLongAddressAsLabelStillShowsTheRealSite() {
        val path = "https://example.org/" + "a".repeat(300)
        assertEquals("$path (example.com)", inline("[$path](https://example.com/x)").text())
        assertEquals("https://example.com/" + "a".repeat(300), inline("[https://example.com/${"a".repeat(300)}](https://example.com/x)").text())
        val domain = "example.org." + "a".repeat(300)
        assertEquals("$domain (example.com)", inline("[$domain](https://example.com/x)").text())
        val words = "palavra ".repeat(40).trim()
        assertEquals(words, inline("[$words](https://example.com/x)").text())
    }

    @Test fun aLabelWithAnAddressInItShowsTheRealSite() {
        val warned = listOf(
            "example.org entrar", "Entrar em example.org", "example.org.", "(example.org)", "example.org\u00A0", "ana@example.org", "example.org@example.com",
            "https://example.org@example.com/", "example.org\\entrar", "https:\\\\example.org", "192.0.2.1", "http://192.0.2.1/x", "http://3221225985", "example.org:443",
            "example\u200B.org", "exam\u00ADple.org", "example\uFF0Eorg", "example\u3002org", "example.o\u2060rg", "\u2800example.org", "EXAMPLE.ORG!", "ftp://example.org",
            "site:https://example.org", "docs/https://example.org", "example.org:https://example.com", "https:/example.org", "svn+ssh://intranet", "example.` org `", "exam`ple.org`",
            "example.org\u0323", "banco.भारत", "example.org_", "_example.org_", "2001:db8::1", "https://2001:db8::1/", "2001:db8:0:0:0:0:0:1", "192.0.2.255",
            "::1", "(::1)", "::db8:1/admin", "::ffff:7f00:1", "ana@2001:db8::1", "2001:db8::1@example.com", "\uFF3B2001:db8::1\uFF3D:443", "Entrar em 2001:db8::1: agora", "fe80::1%eth0", "64:ff9b::c000:201", "https://1::2/",
            "example.\u0323org", "example.org.\u0323", "192.0.2.1\u0323", "example.org\u20DD", "2001:db8::1\u0323", "://example.org",
            "://2001:db8::1", "://::1", ":2001:db8::1", "site:2001:db8::1", "site:::1", "Site: ::1", "site:ana@2001:db8::1", "https://example.com@intranet", "https://example.com@intranet/x", "https://example.com:443@intranet:80",
            "https://example.com@2001:db8::1", "ver+docs.v2://intranet", "1https://intranet",
        )
        for (label in warned) assertTrue(inline("[$label](https://example.com/x)").text().endsWith(" (example.com)"), "no warning: $label")
        val fine = listOf("example.com", "www.example.com.", "Entrar em example.com", "https://example.com:443/a/b.html", "https://ana@example.com/", "o plano", "Plano 3.5, item 2.",
            "S.A. e etc.", "docs/plano.md", "Ana e Bia: fim.",
            "C:\\docs\\plano", "C:\\docs\\plano.md", "https://example.com\\docs\\plano.md", "Ver:/detalhes", "Versão 2026.12.30.1", "192.0.2.256", "example.com_", "Às 12:30:45", "std::vector",
            "https://example.com/?u=https://example.org", "Arquivo .env", "Leia o .md",
            "Opção 1:: confirmar", "Às 12:30::", "e2e::add", "20260::1", "1::2::3", "2026:: ano", "::", "a:::1", "1:2:3:4:5:6:7:8:9", "std::1", "x::20260::1", "https://a@b@example.com/x", "://example.com", "https://example.com/a@intranet", "https://example.com?a@intranet")
        for (label in fine) assertEquals(label, inline("[$label](https://example.com/x)").text())
        assertEquals("192.0.2.1", inline("[192.0.2.1](http://192.0.2.1/x)").text())
        for (label in listOf("2001:db8::1", "http://2001:db8::1/x")) assertEquals(1, Regex.fromLiteral("2001:db8::1").findAll(inline("[$label](http://[2001:db8::1]/x)").text()).count())
    }

    @Test fun charactersThatDisguiseTextAreDropped() {
        assertEquals("abcd", inline("a\u202Eb\u0000c\u2066d").text())
    }

    @Test fun hugeOrTwistedTextIsCheapAndComplete() {
        RichText.blocks("- warm **up** the classes") // loading them is not what is measured
        listOf("*a ", "**a ", "[", "[a](", "`", "a_", "• x → y: ", "https://a(", "*a **b ").forEach { piece ->
            val s = piece.repeat(RichText.MAX_CHARS / piece.length)
            val ms = measureTimeMillis { RichText.blocks(s); RichText.inline(s) }
            println("hostile '$piece': $ms ms")
            assertTrue(ms < 3_000, "'$piece' took $ms ms")
        }
        // Labels and texts at the limit of the contract, of one repeated piece or of a few: the screen waits for them.
        val link = "](https://example.com)"
        val rare = listOf("\u33D9", "\uFDFA", "\uFB03", "a", "a.", "a:", "1:", ":", "/", "://", "a://", "http:", "https://a@", "@", "a@b.", "\u0323", "a\u0323", "\u200B", "é", "-", "_a", "a_", ". ", "中")
        val pieces = rare + listOf("`", "`a ", "*", "**a ", "*a **b ", "(", "]", "“1) ", "\"a ", " • ", "[a `b](https://a.b) ", "**a [x](https://a.b) `", "[a](", "→ x: ", "(“(")
        val runs = (1..60).joinToString("") { "`".repeat(it) + " " }
        val texts = rare.map { it to "[" + it.repeat((4_000 - link.length - 1) / it.length) + link } +
            rare.map { "0$it…z" to "[0" + it.repeat((4_000 - link.length - 3) / it.length) + "z" + link } +
            pieces.map { "Faltam: $it" to "Faltam: • " + it.repeat(3_980 / it.length) } +
            listOf("ticks" to "**a ***b [x](https://a.b) ".repeat(75) + runs, "ticks before" to runs + "**a [x `y](https://a.b) ".repeat(85), "address )" to "{http://".repeat(250) + ")".repeat(2_000), "address ]" to "https://a" + "]".repeat(3_990), "address )." to "https://a/" + ").".repeat(1_990),
                "addresses in emphasis" to "*https://a".repeat(360), "addresses glued" to "**https://a.b/c**;(".repeat(200), "addresses, slash" to "**https://a.b/".repeat(280), "addresses, ]" to "[https://a.b/]b".repeat(260), "addresses, dash" to "https://a.b/c—".repeat(280),
                "spaces" to "a" + " ".repeat(3_990) + "b", "spaces in an item" to "Faltam: • a" + " ".repeat(3_980) + "b", "spaces in a label" to "[a" + " ".repeat(3_970) + "b" + link, "tabs" to "- a" + "\t".repeat(3_990) + "b",
                "brackets" to "(“" + "[".repeat(1_997) + ")".repeat(1_997) + "”)")
        val late = texts.mapNotNull { (name, s) ->
            assertTrue(s.length <= 4_000, name)
            // The time of the processor, and the best of three: a busy machine is not what is measured.
            var ms = Long.MAX_VALUE
            for (turn in 1..3) if (ms >= 60) {
                val start = nanos()
                RichText.blocks(s); RichText.openings(s).lastOrNull()
                ms = minOf(ms, (nanos() - start) / 1_000_000)
            }
            (name to ms).takeIf { ms >= 60 }
        }
        println("hostile 4000 of ${texts.size}: $late ms")
        assertTrue(late.all { it.second < 400 }, "$late")
        // Marks that open and never close, with sentences to cut and notes to look for.
        listOf("(**", "(**a. B ", "(**a → x: B ", "\"(*a. B ", "[(«“a. B ", "**a `b. C ").forEach { piece ->
            val s = piece.repeat(4_000 / piece.length)
            val ms = measureTimeMillis { RichText.blocks(s); RichText.openings(s).lastOrNull() }
            println("unclosed '$piece': $ms ms")
            assertTrue(ms < 1_000, "'$piece' took $ms ms")
        }
        // One mark closes hundreds of them, and every sentence after asks whether it is inside.
        val many = "(**".repeat(700) + "a** " + "Fim. ".repeat(380)
        val time = measureTimeMillis { RichText.blocks(many); RichText.openings(many).lastOrNull() }
        println("unclosed 'many': $time ms")
        assertTrue(time < 1_000, "many took $time ms")
        // What reads a line reads it once: far longer than a card, so that reading it again and again takes many seconds.
        val n = 200_000
        val slow = mutableListOf<String>()
        fun once(name: String, read: () -> Unit) {
            val reading = Thread(read).apply { isDaemon = true }
            val ms = measureTimeMillis { reading.start(); reading.join(4_000) }
            println("unclosed once '$name': $ms ms")
            if (reading.isAlive) slow += name
        }
        val ticks = (1..300).joinToString("") { "`".repeat(it) + " " } // no two alike: none closes
        once("never closed") { RichText.inside("(**a ".repeat(n / 5)) }
        once("closed by one") { RichText.inside("(**a ".repeat(n / 10) + ticks + "a** ") }
        once("closed by one, bold in italic") { RichText.inside("*a **b ".repeat(n / 14) + ticks + "a** ") }
        once("loose backticks") { RichText.inside(ticks + "(**a ".repeat(n / 10) + ticks) }
        once("addresses glued") { RichText.inside("**https://a.b/c**;(".repeat(n / 19)) }
        once("addresses in emphasis") { RichText.inside("*https://a".repeat(n / 10)) }
        once("closers of nothing") { RichText.inside("(".repeat(n / 2) + "]".repeat(n / 2)) }
        once("quotes in brackets") { RichText.inside("(“1) ".repeat(n / 5) + "”)".repeat(n / 5)) }
        once("brackets in quotes") { RichText.inside("(“" + "[".repeat(n / 2) + ")".repeat(n / 2) + "”)") }
        once("quotes left open") { RichText.inside("(" + "“".repeat(n / 2) + ")".repeat(n / 2) + "”)") }
        once("brackets that are no link") { RichText.inside("[a ".repeat(n / 6) + "](" + "[a ".repeat(n / 6)) }
        once("initials") { RichText.sentences(". B ".repeat(n / 20)) }
        once("abbreviations") { RichText.sentences("etc. B ".repeat(n / 20)) }
        assertEquals(emptyList(), slow)
        val huge = "**a** ".repeat(10_000).trim()
        assertEquals(huge, RichText.inline(huge).text())
    }
}
