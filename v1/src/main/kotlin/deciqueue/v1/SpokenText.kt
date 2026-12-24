package deciqueue.v1

/** What happens to a transcription on its way into a text field. It is never sent by itself: the person reads and edits it first. */
object SpokenText {
    /** The transcription goes after what was already written, with one space between them. */
    fun append(written: String, spoken: String): String {
        val new = spoken.trim()
        return when {
            new.isEmpty() -> written
            written.isBlank() -> new
            written.last().isWhitespace() -> written + new
            else -> "$written $new"
        }
    }

    private val symbols = listOf(
        "dois pontos" to ":", "ponto" to ".", "barra" to "/",
        "hífen" to "-", "hifen" to "-", "traço" to "-", "underline" to "_",
    ).map { (word, symbol) -> Regex("(?<![\\p{L}\\d])$word(?![\\p{L}\\d])") to symbol }

    /**
     * An address said aloud: "https dois pontos barra barra relé ponto exemplo
     * ponto com" becomes "https://relé.exemplo.com". Addresses have no spaces
     * or commas, and a transcription often ends in a full stop.
     */
    fun address(spoken: String): String {
        var s = spoken.lowercase()
        for ((word, symbol) in symbols) s = word.replace(s) { symbol }
        return s.replace(Regex("[\\s,;!?]+"), "").trimEnd('.')
    }
}
