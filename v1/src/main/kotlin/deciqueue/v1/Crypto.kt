package deciqueue.v1

import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Message encryption (contract §2): AES-256-GCM, nonce ‖ ciphertext ‖ tag, base64url. */
object Seal {
    const val TO_APP = "to-app"
    const val TO_CLIENT = "to-client"

    fun seal(key: ByteArray, mailbox: String, direction: String, plain: String): String {
        val nonce = randomBytes(12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD("$mailbox/$direction".toByteArray())
        return b64.encodeToString(nonce + cipher.doFinal(plain.toByteArray()))
    }

    /** Returns null for data that does not decrypt with this key, mailbox and direction. */
    fun open(key: ByteArray, mailbox: String, direction: String, sealed: String): String? = runCatching {
        val raw = unb64.decode(sealed)
        require(raw.size > 12 + 16)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, raw, 0, 12))
        cipher.updateAAD("$mailbox/$direction".toByteArray())
        String(cipher.doFinal(raw, 12, raw.size - 12))
    }.getOrNull()
}
