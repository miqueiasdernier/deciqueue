package deciqueue.v1

import java.net.URI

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

    /** [lead]: a short line ending in ":" right before a list, which it introduces, without bold of its own. */
    data class Paragraph(override val spans: List<Span>, val lead: Boolean = false) : Block

    /**
     * A list item. [marker] is "•" or the number as sent ("2.", "(b)"), never
     * recounted. [note] is a labelled remark at its end ("→ recommended: Yes").
     */
    data class Item(val marker: String, val depth: Int, override val spans: List<Span>, val note: List<Span> = emptyList()) : Block

    /** Far above the contract's limits: a longer text is shown as it came, line by line. */
    const val MAX_CHARS = 5_000
    private const val MAX_DEPTH = 3
    private const val LEAD_CHARS = 60
    private const val HOST_CHARS = 253

    private val item = Regex("""^([ \t]*)([•●▪◦‣*-]|\(?\d{1,3}[.)]|\(?[a-z]\))[ \t]+(\S.*)$""")
    private val note = Regex("""[ \t]+(?=(?:→|->)[ \t]+\p{L}[\p{L} ]{0,30}:[ \t]*\S)""")
    private val inlineBullet = Regex("""[ \t]+•[ \t]+""")
    private val url = Regex("""https?://[^\s<>"«»`]+""", RegexOption.IGNORE_CASE)
    private val addressLike = Regex("""^(?:https?://)?((?:[\p{L}\p{N}-]+\.)+\p{L}{2,})(?:[:/?#]\S*)?$""", RegexOption.IGNORE_CASE)

    // snake_case and CONSTANT_CASE names, with "=value" when there is one. The patterns repeat
    // characters, never groups: a group repeated thousands of times overflows Java's matcher.
    private val word = Regex("""(?<![\p{L}\p{N}_/\\@.-])[A-Za-z_][A-Za-z0-9_.]*+""")
    private val value = Regex("""=[^\s,;()«»"]*[^\s,;().:!?…«»"]""")
    private val joint = Regex("""[A-Za-z0-9]_+[A-Za-z0-9]""")

    /** The blocks of a multi-line field: context, consequence, reply… */
    fun blocks(text: String): List<Block> {
        val lines = clean(text).split('\n').flatMap(::splitInlineList)
        val plain = text.length > MAX_CHARS
        val out = mutableListOf<Block>()
        val indents = mutableListOf<Int>() // of the open list's levels
        var raw: String? = null // the open item's text, which an indented line may continue
        fun close(target: Item) { raw?.let { out[out.lastIndex] = itemOf(target.marker, target.depth, it, plain) } }

        for (line in lines) {
            if (line.isBlank()) { raw = null; continue }
            val indent = width(line.takeWhile { it == ' ' || it == '\t' })
            val m = item.matchEntire(line.trimEnd())
            if (m != null) {
                if (out.lastOrNull() !is Item) indents.clear()
                while (indents.isNotEmpty() && indent < indents.last()) indents.removeAt(indents.lastIndex)
                if (indents.isEmpty() || indent > indents.last() + 1) indents.add(indent)
                val marker = m.groupValues[2].let { if (it.length == 1) "•" else it }
                raw = m.groupValues[3]
                (out.lastOrNull() as? Paragraph)?.let { p ->
                    val before = p.spans.joinToString("") { it.text }
                    if (before.endsWith(":") && before.length <= LEAD_CHARS && p.spans.none { it.bold }) out[out.lastIndex] = p.copy(lead = true)
                }
                out += itemOf(marker, minOf(indents.size - 1, MAX_DEPTH), raw!!, plain)
                continue
            }
            val last = out.lastOrNull()
            if (raw != null && last is Item && indent >= 2) {
                raw = raw + " " + line.trim()
                close(last)
                continue
            }
            raw = null
            out += Paragraph(spansOf(line.trim(), plain))
        }
        return out
    }

    /** A one-line field (question, option label): marks inside the line, no lists. */
    fun inline(text: String): List<Span> = spansOf(clean(text).trim(), text.length > MAX_CHARS)

    /** The text without its marks, for places that show no style (notifications). */
    fun plain(text: String): String = inline(text).joinToString("") { it.text }

    private fun spansOf(text: String, plain: Boolean) = if (plain) listOf(Span(text)) else parse(text, Span(""), links = true, level = 0)

    private fun itemOf(marker: String, depth: Int, text: String, plain: Boolean): Item {
        val cut = (if (plain) null else note.findAll(text).lastOrNull { m ->
            // Never inside a mark that would then lose its other half.
            val before = text.substring(0, m.range.first)
            before.isNotBlank() && before.count { it == '`' } % 2 == 0 && before.count { it == '*' } % 2 == 0
        }) ?: return Item(marker, depth, spansOf(text, plain))
        return Item(marker, depth, spansOf(text.substring(0, cut.range.first), false), spansOf(text.substring(cut.range.last + 1), false))
    }

    /** "Waiting: • one • two" on a single line is a list too; "Ana • Shop" is not. */
    private fun splitInlineList(line: String): List<String> {
        val first = inlineBullet.find(line) ?: return listOf(line)
        val head = line.substring(0, first.range.first)
        if (!head.trimEnd().endsWith(":")) return listOf(line)
        return listOf(head) + line.substring(first.range.last + 1).split(inlineBullet).filter { it.isNotBlank() }.map { "• $it" }
    }

    private fun width(blank: String) = blank.length + 3 * blank.count { it == '\t' }

    /** One kind of line break; no control characters, nor the ones that reorder text to disguise it. */
    private fun clean(text: String) = text.replace("\r\n", "\n").replace('\r', '\n')
        .filterNot { c -> (c.isISOControl() && c != '\n' && c != '\t') || c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069' }

    private fun parse(s: String, style: Span, links: Boolean, level: Int): List<Span> {
        val out = mutableListOf<Span>()
        val text = StringBuilder()
        fun flush() { if (text.isNotEmpty()) { out += names(text.toString(), style); text.clear() } }
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '`') {
                val run = runAt(s, i)
                val end = codeEnd(s, i, run)
                if (end > 0) {
                    flush()
                    val inner = s.substring(i + run, end)
                    val body = if (inner.length > 2 && inner.startsWith(' ') && inner.endsWith(' ')) inner.trim() else inner
                    out += style.copy(text = body, code = true)
                    i = end + run
                } else { text.append(s, i, i + run); i += run }
                continue
            }
            if (c == '*') {
                val run = runAt(s, i)
                val end = if (level < 4 && run <= 3 && opens(s, i, run)) closer(s, i + run, run) else -1
                if (end > 0) {
                    flush()
                    val inner = style.copy(bold = style.bold || run >= 2, italic = style.italic || run != 2)
                    out += parse(s.substring(i + run, end), inner, links, level + 1)
                    i = end + run
                } else { text.append(s, i, i + run); i += run }
                continue
            }
            if (links && c == '[' && (i == 0 || s[i - 1] != '!')) {
                val link = linkAt(s, i)
                if (link != null) {
                    flush()
                    out += parse(link.label, style, links = false, level = level + 1).map { it.copy(link = link.url) }
                    // A label that reads as an address of another site says where it really goes.
                    if (link.warnHost != null) out += style.copy(text = " (${link.warnHost})")
                    i = link.end
                    continue
                }
            }
            if (links && (c == 'h' || c == 'H') && (i == 0 || s[i - 1].isWhitespace() || s[i - 1] in "([{<\"'«“‘*—–")) {
                val found = url.matchAt(s, i)?.value?.let(::trimUrl)
                val target = found?.let(::safe)
                if (target != null) {
                    flush()
                    out += style.copy(text = found, link = target)
                    i += found.length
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

    /** Where the code span opened at [i] with [run] backticks closes, or -1. */
    private fun codeEnd(s: String, i: Int, run: Int): Int {
        var j = i + run
        while (j < s.length) {
            if (s[j] != '`') { j++; continue }
            val r = runAt(s, j)
            if (r == run) return j
            j += r
        }
        return -1
    }

    private fun opens(s: String, i: Int, run: Int): Boolean {
        val before = s.getOrNull(i - 1)
        val after = s.getOrNull(i + run) ?: return false
        return (before == null || before.isWhitespace() || before in "([{\"'«“‘—–") &&
            (after.isLetterOrDigit() || after in "`[(\"'«“‘¿¡$€_")
    }

    private fun closes(s: String, i: Int, run: Int): Boolean {
        val before = s.getOrNull(i - 1) ?: return false
        val after = s.getOrNull(i + run)
        return !before.isWhitespace() && before != '/' && (after == null || after.isWhitespace() || after in ".,;:!?…)]}\"'»”’—–")
    }

    /** Where emphasis of [run] asterisks opened before [from] closes, or -1 (then the marks are text). */
    private fun closer(s: String, from: Int, run: Int): Int {
        var j = from
        while (j < s.length) {
            if (s[j] == '`') {
                val r = runAt(s, j)
                val end = codeEnd(s, j, r)
                j = if (end > 0) end + r else j + r
                continue
            }
            if (s[j] != '*') { j++; continue }
            val r = runAt(s, j)
            if (r == run && closes(s, j, r)) return j
            // "**bold with *italic***": the last two close the bold.
            if (run == 2 && r == 3 && closes(s, j, r)) return j + 1
            if (run == 1) {
                // Bold inside italic is fine; any other asterisk means these were not marks.
                val end = if (r == 2 && opens(s, j, 2)) closer(s, j + 2, 2) else -1
                if (end < 0) return -1
                j = end + 2
                continue
            }
            j += r
        }
        return -1
    }

    private class Link(val label: String, val url: String, val warnHost: String?, val end: Int)

    /** `[label](https://…)` at [i], or null: any other target leaves the text as it was sent. */
    private fun linkAt(s: String, i: Int): Link? {
        val close = s.indexOf("](", i + 1).takeIf { it > i + 1 } ?: return null
        val label = s.substring(i + 1, close)
        if ('[' in label || label.isBlank()) return null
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
        val host = URI(target).host
        val said = plainLabel(label).takeIf { it.length <= HOST_CHARS }?.let(addressLike::matchEntire)?.groupValues?.get(1)
        return Link(label, target, host.takeIf { said != null && bare(said) != bare(host) }, j + 1)
    }

    private fun plainLabel(label: String) = label.filterNot { it == '*' || it == '`' }.trim()
    private fun bare(host: String) = host.lowercase().removePrefix("www.")

    /** http(s) with a host, and no `user@` part, which can pass for another site's address. */
    private fun safe(url: String): String? =
        WebLinks.openable(url)?.takeIf { runCatching { URI(it).rawUserInfo }.getOrNull() == null }

    /** A URL in a sentence, without the sentence's punctuation. */
    private fun trimUrl(raw: String): String {
        var u = raw
        while (u.isNotEmpty()) {
            val c = u.last()
            val loose = c in ".,;:!?…'’”*" || (c == ')' && u.count { it == ')' } > u.count { it == '(' }) ||
                (c == ']' && u.count { it == ']' } > u.count { it == '[' })
            if (!loose) break
            u = u.dropLast(1)
        }
        return u
    }
}
