package deciqueue.v1

import deciqueue.v1.RichText.Item
import deciqueue.v1.RichText.Paragraph
import deciqueue.v1.RichText.Span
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

    @Test fun blankLinesAndCarriageReturnsOnlySeparate() {
        assertEquals(listOf("um", "dois", "três"), RichText.blocks("um\r\n\r\n\r\ndois\n   \ntrês\n").map { it.spans.text() })
        assertTrue(RichText.blocks(" \n\n").isEmpty())
    }

    @Test fun bulletsOnOneLineAreAListOnlyAfterAColon() {
        assertEquals(listOf("Faltam:", "a", "b c"), RichText.blocks("Faltam: • a • b c").map { it.spans.text() })
        assertFalse((RichText.blocks("Só **isto**:\n- a")[0] as Paragraph).lead)
        assertEquals(listOf("Ana • Loja • hoje"), RichText.blocks("Ana • Loja • hoje").map { it.spans.text() })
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
        val huge = "**a** ".repeat(10_000).trim()
        assertEquals(huge, RichText.inline(huge).text())
    }
}
