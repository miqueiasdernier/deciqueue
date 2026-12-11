package deciqueue.core

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/** A parsed `deciqueue://pair?base=…&code=…` link (spec §3). */
data class PairLink(val base: String, val code: String) {
    companion object {
        /**
         * Parses a pairing link. Returns null when the text is not one, or when
         * the base would send the code over plain HTTP to a non-loopback host.
         */
        fun parse(text: String): PairLink? {
            val uri = runCatching { URI(text.trim()) }.getOrNull() ?: return null
            if (uri.scheme != "deciqueue" || uri.host != "pair") return null
            val params = (uri.rawQuery ?: return null).split('&').mapNotNull {
                val i = it.indexOf('=')
                if (i <= 0) null else it.substring(0, i) to
                    URLDecoder.decode(it.substring(i + 1), StandardCharsets.UTF_8)
            }.toMap()
            val base = params["base"]?.trimEnd('/') ?: return null
            val code = params["code"]?.takeIf { it.isNotBlank() } ?: return null
            if (!isAllowedBase(base)) return null
            return PairLink(base, code)
        }

        /** HTTPS anywhere; plain HTTP only on loopback (spec §1). */
        fun isAllowedBase(base: String): Boolean {
            val uri = runCatching { URI(base) }.getOrNull() ?: return false
            return when (uri.scheme) {
                "https" -> uri.host != null
                "http" -> uri.host in setOf("localhost", "127.0.0.1", "[::1]", "::1")
                else -> false
            }
        }
    }
}
