package deciqueue.v1

/**
 * How a card says where it comes from (§4.2 origin): a first line that names
 * who asks ("Ana pergunta", or the project), a second with the rest
 * (project, task or session, artifact, the client's own line), and a short
 * name for narrow places. A card without `origin` falls back to its front,
 * then to its owner, then to the client's name; never to an id. The task and
 * the artifact are left out when the question already names them.
 */
data class OriginLines(val head: String, val detail: String?, val short: String)

object Origins {
    private val idLike = Regex("""^(?=.*\d)[0-9a-fA-F-]{8,}$|^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-""")

    /** Whether [text] looks like an id (a UUID, a hex key) rather than a name. */
    fun looksLikeId(text: String) = idLike.containsMatchIn(text.trim())

    /** A name the title already says is not said again. */
    private fun unsaid(text: String?, question: String) = name(text)?.takeIf {
        // As words of their own: "API" is not in "capital".
        !Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(it) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE).containsMatchIn(question)
    }

    /** The subject of a card, or null: blank, an id, or the question itself. */
    fun front(card: Card) = name(card.front)?.takeIf { it != RichText.plain(card.question) }

    /** A name worth showing, or null: blank, or an id. */
    fun name(text: String?) = text?.trim()?.takeIf { it.isNotEmpty() && !looksLikeId(it) }

    fun of(card: Card, clientName: String?): OriginLines {
        val client = name(clientName) ?: "Cliente"
        val o = card.origin ?: return fallback(card, client)
        val agent = name(o.agent)
        val project = name(o.project)
        val session = name(o.session)
        val question = RichText.plain(card.question)
        val task = unsaid(o.task, question)?.let { "Task: $it" }
        val artifact = unsaid(o.artifact, question)?.let { "Artifact «$it»" }
        val label = unsaid(o.label, question)
        val named = unsaid(session, question)
        val sender = project ?: session?.takeIf { it != question }
        return when {
            agent != null -> OriginLines(
                head = "$agent pergunta",
                detail = join(project, task ?: named, artifact, label),
                short = agent,
            )
            o.kind == "person" -> OriginLines("Você", join(project, artifact, label), project ?: "Você")
            sender != null -> {
                OriginLines(sender, join(named.takeIf { it != sender }, task, artifact, label), sender)
            }
            else -> fallback(card, client).let { f -> f.copy(detail = join(task, artifact, label) ?: f.detail) }
        }
    }

    private fun fallback(card: Card, client: String): OriginLines {
        val front = front(card)
        val owner = name(card.owner)
        return when {
            front != null -> OriginLines("De: $front", null, front)
            owner != null -> OriginLines("$owner pergunta", null, owner)
            else -> OriginLines(client, null, client)
        }
    }

    private fun join(vararg parts: String?) = parts.filterNotNull().distinct().joinToString(" · ").ifEmpty { null }
}
