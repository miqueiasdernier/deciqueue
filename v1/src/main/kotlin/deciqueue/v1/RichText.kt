package deciqueue.v1

import java.net.URI
import java.text.Normalizer

/**
 * The text of a card as the app shows it (contract §4.2.1): a small, safe
 * subset of markdown that is also kind to plain text. Every line is a
 * paragraph or a list item; inside a line there are bold, italic, inline code
 * and http(s) links. Nothing else is interpreted: HTML, images, headings and
 * other schemes stay on screen as the characters that were sent.
 *
 * When in doubt a mark is text: `*` only counts around whole words, and `_`
 * and `#` never do, so variable names, paths and globs come out untouched.
 */
object RichText {
    /** A run of characters with one look. [link] is an http(s) URL the browser can open. */
    data class Span(
        val text: String,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val code: Boolean = false,
        val link: String? = null,
    )

    sealed interface Block { val spans: List<Span> }

    /**
     * [lead]: a short line ending in ":" right before a list, which it introduces, without bold of its own.
     * [note]: the line is only a labelled remark ("→ recommended: Yes"), said of the title above it.
     */
    data class Paragraph(override val spans: List<Span>, val lead: Boolean = false, val note: Boolean = false) : Block

    /**
     * A list item. [marker] is "•" or the number as sent ("2.", "(b)"), never
     * recounted. [note] is a labelled remark at its end ("→ recommended: Yes").
     */
    data class Item(val marker: String, val depth: Int, override val spans: List<Span>, val note: List<Span> = emptyList()) : Block

    /** Far above the contract's limits: a longer text is shown as it came, line by line. */
    const val MAX_CHARS = 5_000
    private const val MAX_DEPTH = 3
    private const val LEAD_CHARS = 60

    /** A paragraph longer than this is a wall on a phone: it is broken between sentences, into parts of at least [PART_CHARS]. */
    private const val LONG_CHARS = 240
    private const val PART_CHARS = 120
    private const val REST_CHARS = 60

    /** Longer than anything [notAnEnd] looks for at the end of a sentence. */
    private const val END_CHARS = 40

    private val item = Regex("""^([ \t]*)([•●▪◦‣*-]|\(?\d{1,3}[.)]|\(?[a-z]\))[ \t]+(\S.*)$""")
    // Both start at the first space of a run: started at each one, a long run would be read again and again.
    private val note = Regex("""(?<![ \t])[ \t]++(?=(?:→|->)[ \t]+\p{L}[\p{L} ]{0,30}:[ \t]*\S)""")
    private val noteLine = Regex("""^(?:→|->)[ \t]+\p{L}[\p{L} ]{0,30}:[ \t]*\S.*$""")
    private const val OPENERS = "*`([«“‘\""
    private const val CLOSERS = "*`)]»”’\""
    private const val PAIRS = "()[]«»“”\""
    private val QUOTES = listOf(PAIRS.indexOf('«'), PAIRS.indexOf('“'), PAIRS.indexOf('"'))
    private val sentenceEnd = Regex("""[.!?…][*`)\]»”’"]* +(?=[^\s(])""")

    /** The period of "J.", "S.A.", an abbreviation, or the "1." of an item at the start or after a mark. */
    private val notAnEnd = Regex("""(?:(?:^|[\s(])(?:\p{L}\.)*\p{L}?\.|(?:^|[.:;,!?…)]\s)\s*\(?\d{1,3}\.|(?:^|[\s(])(?:sra?|dra?|ex|p\.ex|pág|art|núm|mrs?|ms|vs|e\.g|i\.e|aprox|av|pç|tel|profa?|eng|etc|nº|no|fig|cap|ltda|cia|ltd|inc)\.)$""", RegexOption.IGNORE_CASE)
    private val inlineBullet = Regex("""(?<![ \t])[ \t]++•[ \t]+""")
    private val webScheme = Regex("""https?:/*""", RegexOption.IGNORE_CASE)
    private val blank = Regex("""[\s\p{Z}\u2800]+""")
    private val notDomain = Regex("""[^\p{L}\p{N}._-]""")
    private val notAddress = Regex("""[^\p{L}\p{N}.:_-]""")
    private val accents = Regex("""\p{M}+""")
    private val hex = Regex("""[0-9a-f]{1,4}""", RegexOption.IGNORE_CASE)

    // snake_case and CONSTANT_CASE names, with "=value" when there is one. The patterns repeat
    // characters, never groups: a group repeated thousands of times overflows Java's matcher.
    private val word = Regex("""(?<![\p{L}\p{N}_/\\@.-])[A-Za-z_][A-Za-z0-9_.]*+""")
    private val value = Regex("""=[^\s,;()«»"]*[^\s,;().:!?…«»"]""")
    private val joint = Regex("""[A-Za-z0-9]_+[A-Za-z0-9]""")

    /** The blocks of a multi-line field: context, consequence, reply… */
    fun blocks(text: String): List<Block> {
        val plain = text.length > MAX_CHARS
        val lines = lines(text, plain)
        val out = mutableListOf<Block>()
        val indents = mutableListOf<Int>() // of the open list's levels

        for (line in lines) {
            if (line.isBlank()) continue
            val indent = width(line.takeWhile { it == ' ' || it == '\t' })
            val m = item.matchEntire(line.trimEnd())
            if (m != null) {
                if (out.lastOrNull() !is Item) indents.clear()
                while (indents.isNotEmpty() && indent < indents.last()) indents.removeAt(indents.lastIndex)
                if (indents.isEmpty() || indent > indents.last() + 1) indents.add(indent)
                val marker = m.groupValues[2].let { if (it.length == 1) "•" else it }
                (out.lastOrNull() as? Paragraph)?.let { p ->
                    val before = p.spans.joinToString("") { it.text }
                    if (before.endsWith(":") && before.length <= LEAD_CHARS && !p.note && p.spans.none { it.bold }) out[out.lastIndex] = p.copy(lead = true)
                }
                out += itemOf(marker, minOf(indents.size - 1, MAX_DEPTH), m.groupValues[3], plain)
                continue
            }
            val text = line.trim()
            when {
                plain -> out += Paragraph(spansOf(text, true))
                noteLine.matches(text) -> out += Paragraph(spansOf(text, false), note = true)
                else -> readable(text).forEach { out += Paragraph(spansOf(it, false)) }
            }
        }
        return out
    }

    /** The lines of a field, a list written in one line as several; an item comes with the indented lines that continue it. */
    private fun lines(text: String, plain: Boolean = false): List<String> {
        val out = mutableListOf<String>()
        var parts: StringBuilder? = null // the open item
        fun close() { parts?.let { out += it.toString() }; parts = null }
        for (line in clean(text).split('\n').flatMap { if (plain) listOf(it) else splitInlineList(it) }) {
            val open = parts
            when {
                item.matches(line.trimEnd()) -> { close(); parts = StringBuilder(line.trimEnd()) }
                open != null && line.isNotBlank() && width(line.takeWhile { it == ' ' || it == '\t' }) >= 2 -> open.append(' ').append(line.trim())
                else -> { close(); out += line }
            }
        }
        close()
        return out
    }

    /** A one-line field (question, option label): marks inside the line, no lists. */
    fun inline(text: String): List<Span> = spansOf(clean(text).trim(), text.length > MAX_CHARS)

    /**
     * The start of a longer field in pieces that can be shown whole: each one is
     * the pieces before it plus a sentence, of a line or of a list item. A line that only
     * introduces a list ("Waiting:") comes with the list's first item. They are
     * made one by one, for a caller that stops at the first that does not fit.
     */
    fun openings(text: String): Sequence<String> = sequence {
        if (text.length > MAX_CHARS) return@sequence
        val so = StringBuilder()
        val lines = lines(text).filter { it.isNotBlank() }
        lines.forEachIndexed { n, line ->
            val leads = lines.getOrNull(n + 1)?.let { item.matches(it.trimEnd()) } == true
            // An item keeps its indentation, which says whose it is.
            val start = item.matchEntire(line.trimEnd())?.let { line.substring(0, it.groups[3]!!.range.first) }.orEmpty()
            val body = line.substring(start.length).trim()
            // A remark ("→ recommended: Yes. Only in tests.") is one piece to its end, with what it is about.
            val remark = noteAt(body)
            val pieces = when {
                noteLine.matches(body) -> listOf(body)
                remark == null -> sentences(body)
                else -> sentences(body.substring(0, remark.first)).let { it.dropLast(1) + (it.last() + body.substring(remark.first)) }
            }
            pieces.forEachIndexed { i, piece ->
                if (so.isNotEmpty()) so.append(if (i == 0) '\n' else ' ')
                so.append(if (i == 0) start else "").append(piece)
                if (!leads || remark != null || noteLine.matches(piece) || !plain(piece).endsWith(':')) yield(so.toString())
            }
        }
    }

    /** A long paragraph as shorter ones, cut between sentences; the words stay the same. */
    private fun readable(text: String): List<String> {
        if (text.length <= LONG_CHARS) return listOf(text)
        val out = mutableListOf<String>()
        val part = StringBuilder()
        var left = text.length
        for (s in sentences(text)) {
            if (part.length >= PART_CHARS && left >= REST_CHARS) { out += part.toString(); part.clear() }
            if (part.isNotEmpty()) part.append(' ')
            part.append(s)
            left -= s.length + 1
        }
        if (part.isNotEmpty()) out += part.toString()
        return out
    }

    /**
     * The sentences of a line: each ends at the space after its mark. Not inside a
     * quote, a bracket or a mark, after an abbreviation or the number of
     * an item, nor before lower case or a remark in parentheses. When in doubt the
     * text stays together.
     */
    internal fun sentences(s: String): List<String> {
        val out = mutableListOf<String>()
        val inside = inside(s)
        var start = 0
        for (m in sentenceEnd.findAll(s)) {
            val after = m.range.last + 1
            val end = m.range.first + m.value.trimEnd().length
            val next = (after until s.length).firstOrNull { s[it] !in OPENERS }?.let { s[it] }
            if (next == null || next.isLowerCase() || inside[end]) continue
            // Only the end is looked at: a text without an end of sentence would be read again at each mark.
            if (notAnEnd.containsMatchIn(s.substring(maxOf(start, end - END_CHARS), end).trimEnd { it in CLOSERS })) continue
            out += s.substring(start, end)
            start = after
        }
        if (start < s.length) out += s.substring(start)
        return out
    }

    /**
     * Where a line may not be cut: `[n]` says whether the place before its character n is
     * inside code, emphasis, brackets or quotes. Only what really closes counts: a loose
     * mark ("*args", "1)") is text and holds nothing. The line is read once.
     */
    internal fun inside(s: String): BooleanArray {
        val marks = Marks(s, links = true)
        val step = IntArray(s.length + 2) // +1 where something opens, -1 where it closes
        fun hold(open: Int, close: Int) { step[open + 1]++; step[close + 1]-- }
        // The line with its code and links covered: what is written in them opens and closes nothing around.
        val said = StringBuilder(s)
        var closed = 0 // after the last emphasis: a mark inside it closes nothing after it
        var i = 0
        while (i < s.length) {
            val end = marks.ends[i].takeIf { it > 0 } ?: marks.addresses[i]?.end ?: 0
            if (end > 0) {
                hold(i, end - 1)
                while (i < end) said[i++] = 'x'
            } else if (s[i] == '*' && i >= closed) {
                val run = runAt(s, i)
                val close = if (run <= 3 && opens(s, i, run)) marks.closer(i + run, run) else -1
                if (close > 0) { hold(i, close + run - 1); closed = close + run }
                i += run
            } else i++
        }
        val quoteEnds = quoteEnds(said)
        val spare = arrayOfNulls<BooleanArray>(PAIRS.length)
        fun closesAfter(kind: Int, at: Int) = (spare[kind] ?: spareAfter(said, quoteEnds, PAIRS[kind - 1], PAIRS[kind]).also { spare[kind] = it })[at]
        val lastQuote = said.lastIndexOf('"')
        val open = ArrayDeque<Int>() // the brackets and quotes still open, and the same by kind
        val openOf = List(PAIRS.length) { ArrayDeque<Int>() }
        i = 0
        while (i < s.length) {
            val c = said[i]
            val kind = PAIRS.indexOf(c)
            if (kind >= 0) {
                val opener = if (c == '"') kind else kind - kind % 2
                val at = openOf[opener].lastOrNull()
                if (at != null && (c == '"' || kind != opener)) {
                    // The "1)" of a text quoted inside brackets closes neither: the quote ends ahead, and the bracket after it.
                    val quoted = QUOTES.any { quote ->
                        quote != opener && openOf[quote].asReversed().asSequence().takeWhile { it > at }.map { quoteEnds[it] }
                            .any { it > i && if (c == '"') it < lastQuote else closesAfter(kind, it) }
                    }
                    if (!quoted) {
                        do { val last = open.removeLast(); openOf[PAIRS.indexOf(s[last])].removeLast() } while (last != at)
                        hold(at, i)
                    }
                } else if (kind == opener && (c != '"' || opensQuote(said, i))) { open.addLast(i); openOf[kind].addLast(i) }
            }
            i++
        }
        var depth = 0
        return BooleanArray(s.length + 1) { n -> depth += step[n]; depth > 0 }
    }

    /**
     * Whether there is, after each place, a [close] that no [open] asks for: the ")" of "(b)" ends
     * no other bracket. An [open] left alone inside a quote ("“(a”") asks for nothing outside it.
     */
    private fun spareAfter(s: CharSequence, quoteEnds: IntArray, open: Char, close: Char): BooleanArray {
        val starts = IntArray(s.length) { -1 }
        quoteEnds.forEachIndexed { start, end -> if (end > 0) starts[end] = start }
        val out = BooleanArray(s.length)
        val quotes = ArrayDeque<Pair<Int, Int>>() // where each quote around begins, and what was spare after it
        var here = 0
        var all = 0
        for (i in s.lastIndex downTo 0) {
            out[i] = all > 0
            if (starts[i] >= 0) { quotes.addLast(starts[i] to here); here = 0 }
            if (s[i] == close) { here++; all++ } else if (s[i] == open && here > 0) { here--; all-- }
            while (quotes.isNotEmpty() && quotes.last().first >= i) here += quotes.removeLast().second
        }
        return out
    }

    /** A '"' right after a word or a number (5") opens no quote. */
    private fun opensQuote(s: CharSequence, i: Int) = i == 0 || !s[i - 1].isLetterOrDigit()

    /**
     * Where the quote opened at each place closes, 0 when it does not. The curly ones say by themselves which
     * is which; a '"' inside them is of the text they quote and closes none from outside, while there is another ahead.
     */
    private fun quoteEnds(s: CharSequence): IntArray {
        val ends = IntArray(s.length)
        val open = List(PAIRS.length) { ArrayDeque<Int>() }
        s.forEachIndexed { i, c ->
            val kind = PAIRS.indexOf(c)
            when {
                c == '"' || kind < PAIRS.indexOf('«') -> {}
                kind % 2 == 0 -> open[kind].addLast(i)
                else -> open[kind - 1].removeLastOrNull()?.let { ends[it] = i }
            }
        }
        val last = s.lastIndexOf('"')
        val around = ArrayDeque<Pair<Int, Int>>() // where each curly quote around ends, and the '"' open before it
        var straight = -1
        s.forEachIndexed { i, c ->
            while (around.isNotEmpty() && around.last().first <= i) straight = around.removeLast().second
            if (c != '"') { if (ends[i] in 1 until last) { around.addLast(ends[i] to straight); straight = -1 } }
            else if (straight >= 0) { ends[straight] = i; straight = -1 }
            else if (opensQuote(s, i)) straight = i
        }
        return ends
    }

    /** The text without its marks, for places that show no style (notifications). */
    fun plain(text: String): String = inline(text).joinToString("") { it.text }

    private fun spansOf(text: String, plain: Boolean) = if (plain) listOf(Span(text)) else parse(text, Span(""), links = true, level = 0)

    private fun itemOf(marker: String, depth: Int, text: String, plain: Boolean): Item {
        val cut = (if (plain) null else noteAt(text)) ?: return Item(marker, depth, spansOf(text, plain))
        return Item(marker, depth, spansOf(text.substring(0, cut.first), false), spansOf(text.substring(cut.last + 1), false))
    }

    /** The space before the last remark of a line, never inside quotes, brackets or a mark that would then lose its other half. */
    private fun noteAt(text: String): IntRange? {
        val found = note.findAll(text).toList().ifEmpty { return null }
        val inside = inside(text)
        val said = text.indexOfFirst { !it.isWhitespace() }
        return found.lastOrNull { said < it.range.first && !inside[it.range.first] }?.range
    }

    /** "Waiting: • one • two" on a single line is a list too; "Ana • Shop" is not. */
    private fun splitInlineList(line: String): List<String> {
        val first = inlineBullet.find(line) ?: return listOf(line)
        val head = line.substring(0, first.range.first)
        if (!head.trimEnd().endsWith(":")) return listOf(line)
        val inside = inside(line)
        if (inside[first.range.first]) return listOf(line)
        val out = mutableListOf(head)
        var start = first.range.last + 1
        fun item(end: Int) { line.substring(start, end).let { if (it.isNotBlank()) out += "• $it" } }
        for (m in inlineBullet.findAll(line, start)) if (!inside[m.range.first]) { item(m.range.first); start = m.range.last + 1 }
        item(line.length)
        return out
    }

    private fun width(blank: String) = blank.length + 3 * blank.count { it == '\t' }

    /** One kind of line break; no control characters, nor the ones that reorder text to disguise it. */
    private fun clean(text: String) = text.replace("\r\n", "\n").replace('\r', '\n')
        .filterNot { c -> (c.isISOControl() && c != '\n' && c != '\t') || c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069' }

    private fun parse(s: String, style: Span, links: Boolean, level: Int): List<Span> {
        val out = mutableListOf<Span>()
        val text = StringBuilder()
        val marks = Marks(s, links)
        fun flush() { if (text.isNotEmpty()) { out += names(text.toString(), style); text.clear() } }
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '`') {
                val run = runAt(s, i)
                val end = marks.ends[i] - run
                if (end > 0) {
                    flush()
                    val inner = s.substring(i + run, end)
                    val body = if (inner.isNotBlank() && inner.startsWith(' ') && inner.endsWith(' ')) inner.trim() else inner
                    out += style.copy(text = body, code = true)
                    i = end + run
                } else { text.append(s, i, i + run); i += run }
                continue
            }
            if (c == '*') {
                val run = runAt(s, i)
                val end = if (level < 4 && run <= 3 && opens(s, i, run)) marks.closer(i + run, run) else -1
                if (end > 0) {
                    flush()
                    val inner = style.copy(bold = style.bold || run >= 2, italic = style.italic || run != 2)
                    out += parse(s.substring(i + run, end), inner, links, level + 1)
                    i = end + run
                } else { text.append(s, i, i + run); i += run }
                continue
            }
            if (c == '[') {
                val link = marks.links[i]
                if (link != null) {
                    flush()
                    val label = parse(link.label, style, links = false, level = level + 1)
                    out += label.map { it.copy(link = link.url) }
                    // A label that reads as an address of another site says where it really goes.
                    val host = URI(link.url).host
                    if (posesAsAnother(label.joinToString("") { it.text }, host)) out += style.copy(text = " ($host)")
                    i = link.end
                    continue
                }
            }
            if (links) {
                val address = marks.addresses[i]
                if (address != null) {
                    flush()
                    out += style.copy(text = address.label, link = address.url)
                    i = address.end
                    continue
                }
            }
            text.append(c)
            i++
        }
        flush()
        return out
    }

    /** Variable names get the look of code even without backticks; the characters stay the same. */
    private fun names(text: String, style: Span): List<Span> {
        val out = mutableListOf<Span>()
        var at = 0
        for (m in word.findAll(text)) {
            val name = m.value.trimEnd('.')
            if (m.range.first < at || !joint.containsMatchIn(name)) continue
            var end = m.range.first + name.length
            value.matchAt(text, end)?.let { end = it.range.last + 1 }
            // Part of something longer (a path, an address, an accented word): text.
            if (text.getOrNull(end)?.let { it.isLetterOrDigit() || it in "/\\@" } == true) continue
            if (m.range.first > at) out += style.copy(text = text.substring(at, m.range.first))
            out += style.copy(text = text.substring(m.range.first, end), code = true)
            at = end
        }
        if (at < text.length) out += style.copy(text = text.substring(at))
        return out
    }

    private fun runAt(s: String, i: Int): Int { var j = i; while (j < s.length && s[j] == s[i]) j++; return j - i }

    private fun opens(s: String, i: Int, run: Int): Boolean {
        val before = s.getOrNull(i - 1)
        val after = s.getOrNull(i + run) ?: return false
        return (before == null || before.isWhitespace() || before in "([{\"'«“‘—–") &&
            (after.isLetterOrDigit() || after in "`[(\"'«“‘¿¡$€_")
    }

    /** A mark right after a "/" is of a path with a wildcard, unless what it closes is a web address alone ([slash]). */
    private fun closes(s: String, i: Int, run: Int, slash: Boolean = false): Boolean {
        val before = s.getOrNull(i - 1) ?: return false
        val after = s.getOrNull(i + run)
        return !before.isWhitespace() && (before != '/' || slash) && (after == null || after.isWhitespace() || after in ".,;:!?…)]}\"'»”’—–")
    }

    /**
     * Where the marks of a line close. What is code and what is a link is read once, from the start, and
     * a mark inside them closes nothing outside. The rest keeps what it already read, so that many
     * marks do not read the line many times.
     */
    private class Marks(private val s: String, links: Boolean) {
        /** Where the code or the link that starts at each place ends, 0 where none does. An address alone is not here: emphasis may close right after it. */
        val ends = IntArray(s.length)
        val links = mutableMapOf<Int, Link>()

        /** The addresses alone in the text, by where each starts. */
        val addresses = mutableMapOf<Int, Link>()

        /** The asterisks right after each address that has none, by where the address starts. */
        private val star = mutableMapOf<Int, Int>()

        /** The asterisks that are of an address, the ones right after one, and the ones that surely are a mark there. */
        private val inside = BooleanArray(s.length)
        private val after = BooleanArray(s.length)
        private val mark = BooleanArray(s.length)

        init {
            var i = 0
            var close = 0 // of the label being read
            while (i < s.length) {
                if (s[i] == '`') {
                    val run = runAt(s, i)
                    val end = codeEnd(i, run)
                    if (end > 0) ends[i] = end + run
                    i = maxOf(i, end) + run
                } else if (links && s[i] == '[' && (i == 0 || s[i - 1] != '!')) {
                    if (close in 0..i) close = s.indexOf("](", i + 1)
                    val link = if (close < 0) null else linkAt(s, i, close)
                    if (link != null) { ends[i] = link.end; this.links[i] = link }
                    i = link?.end ?: (i + 1)
                } else i++
            }
            i = 0
            val open = BooleanArray(4) // the marks open at this place, by how many asterisks they have
            while (i < s.length) {
                if (ends[i] > 0) { i = ends[i]; continue }
                if (s[i] == '*' && !inside[i]) {
                    val run = runAt(s, i)
                    if (run <= 3) { if (begins(i, run)) open[run] = true else if (mark[i] || closes(s, i, run, slash = true)) open[run] = false }
                    i += run
                    continue
                }
                val end = addressEnd(i, open)
                val url = if (end > i) s.substring(i, end) else ""
                val safe = if (end > i) safe(url) else null
                if (safe != null) addresses[i] = Link(url, safe, end)
                i = if (safe != null) end else i + 1
            }
        }

        /**
         * Where the address that starts at [i] ends, or 0 when none does: at a space, at a ")" or "]" that closes
         * nothing in it, at a dash or a curly quote, or at the first asterisks that close an [open] mark ([parts]).
         * Any other asterisk is of the address. The sentence's punctuation is left out.
         */
        private fun addressEnd(i: Int, open: BooleanArray): Int {
            if (s[i] != 'h' && s[i] != 'H' || i > 0 && !s[i - 1].isWhitespace() && s[i - 1] !in "([{<\"'«“‘*—–") return 0
            val site = i + schemeAt(s, i)
            if (site == i) return 0
            var round = 0
            var square = 0
            var end = site
            while (end < s.length && s[end] !in " \t\n\u000B\u000C\r<>\"«»`—“”") {
                when (s[end]) { '(' -> round++; ')' -> round--; '[' -> square++; ']' -> square-- }
                if (round < 0 || square < 0) break
                if (s[end] != '*') { end++; continue }
                val run = runAt(s, end)
                if (run <= 3 && open[run] && parts(end, run)) { mark[end] = true; break }
                end += run
            }
            while (end > site && s[end - 1] in ".,;:!?…'’*") end--
            if (end == site) return 0
            var wildcard = false
            for (j in i until end) if (s[j] == '*') { inside[j] = true; wildcard = true }
            if (end < s.length && s[end] == '*') { after[end] = true; if (!wildcard) star[i] = end }
            return end
        }

        /**
         * Whether the asterisks at [i], in an address, close the mark of [run] asterisks open before it: another
         * address or the same mark on a word comes right after, or they are at the end of a word. Not when the next
         * ones may be the mark that closes, nor for the "*" of a path or of "a*.pdf".
         */
        private fun parts(i: Int, run: Int): Boolean {
            var j = i + run
            while (j < s.length && s[j] != '*' && s[j] != '/' && !s[j].isLetterOrDigit() && !s[j].isWhitespace()) j++
            val again = j > i + run && j < s.length && s[j] == '*' && runAt(s, j) == run
            if (again && schemeAt(s, j + run) > 0) return true
            if (schemeAt(s, j) == 0 && run == 1 && (s[i - 1] == '/' || s.getOrNull(i + 1) == '.')) return false
            if (again && s.getOrNull(j + run)?.isLetterOrDigit() == true) return closes(s, i, run, slash = true)
            return (schemeAt(s, j) > 0 || closes(s, i, run)) && !ahead(i + run, run, opening = false)
        }

        /** Whether the asterisks at [i] open something, or have an address right after them, which is what they are for. */
        private fun begins(i: Int, run: Int) = opens(s, i, run) || schemeAt(s, i + run) > 0

        /**
         * Whether the next asterisks from [start], [run] or more of them, open something ([opening]), or open
         * nothing and may be the mark that closes. Neither when there are none.
         */
        private fun ahead(start: Int, run: Int, opening: Boolean): Boolean {
            var j = start
            while (j < s.length) {
                val r = if (s[j] == '*') runAt(s, j) else 0
                if (r >= run) return opening == begins(j, r)
                j = maxOf(j + maxOf(r, 1), ends[j])
            }
            return false
        }

        // From where "**" and "***" were last looked for, and where they close: the same for all that open in between.
        private val from = IntArray(4)
        private val until = IntArray(4) { -1 }
        private val found = BooleanArray(4)
        private var stop = 0 // how far the last search that found nothing went

        /** Where the code span opened at [i] with [run] backticks closes, or -1. */
        private fun codeEnd(i: Int, run: Int): Int {
            var j = i + run
            while (j < s.length) {
                if (s[j] != '`') { j++; continue }
                val r = runAt(s, j)
                if (r == run) return j
                j += r
            }
            return -1
        }

        /** Where emphasis of [run] asterisks opened before [start] closes, or -1 (then the marks are text). */
        fun closer(start: Int, run: Int): Int {
            // An address alone may end in a "/".
            val end = star[start]
            if (end != null && s[end - 1] == '/' && runAt(s, end) == run && closes(s, end, run, slash = true) && !ahead(end + run, run, opening = false)) return end
            if (run == 1) return find(start, 1)
            if (start !in from[run]..until[run]) { from[run] = start; until[run] = find(start, run).also { found[run] = it >= 0 }.let { if (it < 0) stop else it } }
            return if (found[run]) until[run] else -1
        }

        private fun find(start: Int, run: Int): Int {
            var j = start
            stop = s.length
            while (j < s.length) {
                if (ends[j] > 0) { j = ends[j]; continue }
                if (s[j] != '*') { j++; continue }
                val r = runAt(s, j)
                val closes = mark[j] || !inside[j] && closes(s, j, r)
                // After an address, one asterisk may be a wildcard of it.
                if (r == run && closes && (run > 1 || mark[j] || !after[j] || !ahead(j + 1, 1, opening = false))) return j
                // "**bold with *italic***": the last two close the bold.
                if (run == 2 && r == 3 && closes) return j + 1
                // In doubt after a "/", and what comes next opens on its own: the mark that closes ahead is of that one.
                if (run > 1 && r >= run && s[j - 1] == '/' && closes(s, j, r, slash = true) && ahead(j + r, run, opening = true)) { stop = j; return -1 }
                if (run == 1) {
                    // Bold inside italic is fine; any other asterisk means these were not marks.
                    val end = if (r == 2 && opens(s, j, 2)) closer(j + 2, 2) else -1
                    if (end < 0) return -1
                    j = end + 2
                    continue
                }
                j += r
            }
            return -1
        }
    }

    private class Link(val label: String, val url: String, val end: Int)

    /** `[label](https://…)` at [i], its label ending at [close], or null: any other target leaves the text as it was sent. */
    private fun linkAt(s: String, i: Int, close: Int): Link? {
        if (s.indexOf('[', i + 1) in 0 until close) return null
        val label = s.substring(i + 1, close)
        if (label.isBlank() || hasLooseBracket(label)) return null
        var open = 1
        var j = close + 2
        while (j < s.length) {
            val c = s[j]
            if (c.isWhitespace()) return null
            if (c == '(') open++
            if (c == ')' && --open == 0) break
            j++
        }
        if (j >= s.length) return null
        val target = safe(s.substring(close + 2, j)) ?: return null
        return Link(label, target, j + 1)
    }

    /** The length of the "http://" or "https://" at [i], or 0. */
    private fun schemeAt(s: String, i: Int) = if (s.startsWith("https://", i, ignoreCase = true)) 8 else if (s.startsWith("http://", i, ignoreCase = true)) 7 else 0

    /** Whether a "]" of the label is outside its code. */
    private fun hasLooseBracket(label: String): Boolean {
        if (']' !in label) return false
        val code = Marks(label, links = false).ends
        var i = 0
        while (i < label.length) { if (label[i] == ']') return true; i = maxOf(i + 1, code[i]) }
        return false
    }

    /**
     * Whether a label, as it is on the screen, has the address of a site that is not [host]: a
     * domain or an IP, with what may come around it (words, a scheme, a path, a port, `user@`,
     * punctuation), and without the characters that do not show. "docs/plan.md" is a path, so
     * only what comes before the first "/", or after a scheme, is a site.
     */
    private fun posesAsAnother(label: String, host: String): Boolean {
        val seen = StringBuilder()
        label.codePoints().filter { !unseen(it) }.forEach { seen.appendCodePoint(it) }
        val text = Normalizer.normalize(seen, Normalizer.Form.NFKC).replace(accents, "").replace('\u3002', '.').replace('\\', '/')
        return text.split(blank).any { word ->
            val scheme = schemeIn(word)
            val start = word.substring(0, scheme?.first ?: word.length)
            val before = sitesIn(start.trimStart { !it.isLetterOrDigit() }) + ipv6In(start.trimStart { !it.isLetterOrDigit() && it != ':' }).filter(::looksIpv6)
            val named = siteOf(scheme?.let { word.substring(it.last + 1) }.orEmpty())
            // After "https://" anything is a site, even without a dot; the browser goes to what is after the last "@".
            val after = hostsIn(named) + if ('@' in named) hostsIn(named.substringAfterLast('@')) else emptyList()
            (before + after).any { bare(it) != bare(host) }
        }
    }

    /** The first "https:", "scheme://" or "://" of a word, with all its "/". It reads the word once, however long. */
    private fun schemeIn(word: String): IntRange? {
        val web = webScheme.find(word)?.range
        val at = word.indexOf("://").takeIf { it >= 0 } ?: return web
        var start = at
        while (start > 0 && word[start - 1].let { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "+.-" }) start--
        while (start < at && !word[start].isLetter()) start++
        if (web != null && web.first <= start) return web
        var end = at + 3
        while (end < word.length && word[end] == '/') end++
        return start until end
    }

    private fun siteOf(address: String) = address.takeWhile { it !in "/?#" }

    private fun partsOf(address: String) = siteOf(address).split(notDomain).map { it.trim('.', '-', '_') }.filter { it.isNotEmpty() }

    private fun sitesIn(address: String) = partsOf(address).filter(::siteName)

    private fun hostsIn(address: String) = (sitesIn(address) + ipv6In(address)).ifEmpty { partsOf(address).take(1) }

    /** The IPv6 addresses of "user@2001:db8::1", "[2001:db8::1]:443", "site:2001:db8::1" or "2001:db8::1:". */
    private fun ipv6In(address: String) = siteOf(address).split(notAddress).map { it.trim('.', '-', '_') }
        .map { if (it.endsWith(':') && !it.endsWith("::")) it.dropLast(1) else it }.map(::withoutPrefix).filter(::ipv6)

    /** "2001:db8::1" of "site:2001:db8::1" or ":2001:db8::1": what comes before is no group of an address. */
    private fun withoutPrefix(s: String): String {
        var i = 0
        while (true) {
            val colon = s.indexOf(':', i)
            if (colon < 0 || (if (colon == i) s.startsWith("::", i) && !s.startsWith(":::", i) else colon - i <= 4 && hex.matches(s.substring(i, colon)))) return s.substring(i)
            i = colon + 1
        }
    }

    /** Eight groups of up to four hexadecimal digits, or fewer around one "::". */
    private fun ipv6(s: String): Boolean {
        if (s.length !in 2..39) return false
        val halves = s.split("::")
        val groups = halves.filter { it.isNotEmpty() }.flatMap { it.split(':') }
        return (if (halves.size == 1) groups.size == 8 else halves.size == 2 && groups.size in 1..7) && groups.all(hex::matches)
    }

    /**
     * Whether an IPv6 address in the middle of a text is meant as one: "1::", "12:30::" and
     * "e2e::add" are addresses too, but of no site. One in use starts with "::" or with
     * four digits ("2001:", "fe80:"), or is long.
     */
    private fun looksIpv6(s: String): Boolean {
        val groups = s.split(':').filter { it.isNotEmpty() }
        return s.any { it in '0'..'9' } && (s.startsWith("::") || groups.size > 3 || groups.size > 1 && groups[0].length == 4)
    }

    /** "shop.example.com" or "192.0.2.1"; not "3.5", "2026.12.30.1" nor "etc". */
    private fun siteName(s: String): Boolean {
        val parts = s.split('.')
        if (parts.size < 2 || parts.any { it.isEmpty() }) return false
        val last = parts.last()
        return last.length > 1 && last.all { it.isLetter() } || last.startsWith("xn--", true) ||
            parts.size == 4 && parts.all { p -> p.length <= 3 && p.all { it in '0'..'9' } && p.toInt() <= 255 }
    }

    /** Characters that take no place on the screen: controls, joiners, fillers and variation marks. */
    private fun unseen(c: Int) = Character.getType(c) == Character.FORMAT.toInt() || Character.isISOControl(c) && !Character.isWhitespace(c) ||
        c == 0x034F || c == 0x115F || c == 0x1160 || c in 0x17B4..0x17B5 || c in 0x180B..0x180F || c == 0x3164 || c == 0xFFA0 || c in 0xFE00..0xFE0F || c in 0xE0000..0xE0FFF

    private fun bare(host: String) = host.lowercase().trim('[', ']').trimEnd('.').removePrefix("www.")

    /** http(s) with a host, and no `user@` part, which can pass for another site's address. */
    private fun safe(url: String): String? =
        WebLinks.openable(url)?.takeIf { runCatching { URI(it).rawUserInfo }.getOrNull() == null }
}
