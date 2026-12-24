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
}
