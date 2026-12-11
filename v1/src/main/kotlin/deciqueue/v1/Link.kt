package deciqueue.v1

import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

internal val b64 = Base64.getUrlEncoder().withoutPadding()
internal val unb64 = Base64.getUrlDecoder()
private val random = SecureRandom()

internal fun randomBytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }
internal fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

/**
 * A connection link (contract §1): `https://<relay>/c/<mailbox>#k=<key>&p=<pairing>`.
 * The key and the pairing code live after `#`, so they never reach the relay.
 */
data class ConnectionLink(val relay: String, val mailbox: String, val key: ByteArray, val pairing: String) {
    override fun toString(): String = "$relay/c/$mailbox#k=${b64.encodeToString(key)}&p=$pairing"

    val pairingHash: String get() = b64.encodeToString(sha256(pairing.toByteArray()))

    override fun equals(other: Any?) = other is ConnectionLink && other.toString() == toString()
    override fun hashCode() = toString().hashCode()

    companion object {
        /** A new pairing code (16 random bytes) and key (32 random bytes). */
        fun newSecrets(): Pair<ByteArray, String> = randomBytes(32) to b64.encodeToString(randomBytes(16))

        /**
         * Parses a link. Returns null when it is not one, or when it would talk
         * to a relay over plain HTTP outside loopback.
         */
        fun parse(text: String): ConnectionLink? {
            val uri = runCatching { URI(text.trim()) }.getOrNull() ?: return null
            if (!isAllowedRelay(uri)) return null
            val path = uri.rawPath ?: return null
            val i = path.lastIndexOf("/c/")
            if (i < 0) return null
            val mailbox = path.substring(i + 3).takeIf { it.matches(Regex("[A-Za-z0-9_-]{8,64}")) } ?: return null
            val params = (uri.rawFragment ?: return null).split('&').mapNotNull {
                val j = it.indexOf('=')
                if (j <= 0) null else it.substring(0, j) to it.substring(j + 1)
            }.toMap()
            val key = params["k"]?.let { runCatching { unb64.decode(it) }.getOrNull() }?.takeIf { it.size == 32 } ?: return null
            val pairing = params["p"]?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{16,64}")) } ?: return null
            val relay = uri.scheme + "://" + uri.rawAuthority + path.substring(0, i)
            return ConnectionLink(relay, mailbox, key, pairing)
        }

        /** HTTPS anywhere; plain HTTP only on loopback. */
        fun isAllowedRelay(uri: URI): Boolean = when (uri.scheme) {
            "https" -> uri.host != null
            "http" -> uri.host in setOf("localhost", "127.0.0.1", "[::1]", "::1")
            else -> false
        }
    }
}
