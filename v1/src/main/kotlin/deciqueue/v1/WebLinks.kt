package deciqueue.v1

import java.net.URI

/**
 * A card's link as the phone can open it (contract §4.2: `link.url` is an
 * absolute http(s) URL). Anything else — empty, a bare path such as
 * `/app/artifact/x`, another scheme — cannot be opened in a browser, and the
 * app says so instead of a button that does nothing.
 */
object WebLinks {
    fun openable(url: String?): String? {
        val text = url?.trim().orEmpty()
        if (text.isEmpty()) return null
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https" && scheme != "http") return null
        if (uri.host.isNullOrBlank()) return null
        return text
    }
}
