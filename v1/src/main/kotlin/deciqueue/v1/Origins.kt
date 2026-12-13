package deciqueue.v1

/**
 * How a card says where it comes from (§4.2 origin): a first line that names
 * who asks ("Ana pergunta", or the project), a second with the rest
 * (project, task or session, artifact, the client's own line), and a short
 * name for narrow places. A card without `origin` falls back to its front,
 * then to its owner, then to the client's name; never to an id.
 */
data class OriginLines(val head: String, val detail: String?, val short: String)

object Origins {
    private val idLike = Regex("""^(?=.*\d)[0-9a-fA-F-]{8,}$|^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-""")

    /** Whether [text] looks like an id (a UUID, a hex key) rather than a name. */
    fun looksLikeId(text: String) = idLike.containsMatchIn(text.trim())

    private fun clean(text: String?) = text?.trim()?.takeIf { it.isNotEmpty() && !looksLikeId(it) }

    fun of(card: Card, clientName: String?): OriginLines {
        val client = clean(clientName) ?: "Cliente"
        val o = card.origin ?: return fallback(card, client)
        val agent = clean(o.agent)
        val project = clean(o.project)
        val session = clean(o.session)
        val task = clean(o.task)?.let { "Task: $it" }
        val artifact = clean(o.artifact)?.let { "Artifact «$it»" }
        val label = clean(o.label)
        return when {
            agent != null -> OriginLines(
                head = "$agent pergunta",
                detail = join(project, task ?: session, artifact, label),
                short = agent,
            )
            o.kind == "person" -> OriginLines("Você", join(project, artifact, label), project ?: "Você")
            project != null || session != null -> {
                val head = project ?: session!!
                OriginLines(head, join(session.takeIf { it != head }, task, artifact, label), head)
            }
            else -> fallback(card, client).let { f -> f.copy(detail = join(task, artifact, label) ?: f.detail) }
        }
    }

    private fun fallback(card: Card, client: String): OriginLines {
        val front = clean(card.front)
        val owner = clean(card.owner)
        return when {
            front != null -> OriginLines("De: $front", null, front)
            owner != null -> OriginLines("$owner pergunta", null, owner)
            else -> OriginLines(client, null, client)
        }
    }

    private fun join(vararg parts: String?) = parts.filterNotNull().distinct().joinToString(" · ").ifEmpty { null }
}
