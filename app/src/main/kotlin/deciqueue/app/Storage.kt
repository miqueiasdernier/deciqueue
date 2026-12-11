package deciqueue.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import deciqueue.core.DqJson
import deciqueue.core.OutboxStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A paired source. The credential is kept encrypted by a non-exportable Keystore key. */
@Serializable
data class SourceConfig(
    val id: String,
    val name: String,
    val base: String,
    val deviceId: String,
    val sealedCredential: String,
    val cursor: String? = null,
)

/** AES-GCM key in AndroidKeystore; the credential never sits in plain text on disk. */
object Vault {
    private const val ALIAS = "deciqueue-credentials"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    fun seal(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = c.iv + c.doFinal(plain.toByteArray())
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun open(sealed: String): String {
        val all = Base64.decode(sealed, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all, 0, 12))
        return String(c.doFinal(all, 12, all.size - 12))
    }
}

/** Small JSON files in the app's private directory. */
class Files(context: Context) {
    private val dir = context.filesDir

    fun loadSources(): List<SourceConfig> =
        read("sources.json")?.let { DqJson.decodeFromString<List<SourceConfig>>(it) } ?: emptyList()

    fun saveSources(list: List<SourceConfig>) = write("sources.json", DqJson.encodeToString(list))

    /** Records a pairing code as handled; false when it already was. Keeps the last 20. */
    @Synchronized
    fun markPairCodeUsed(code: String): Boolean {
        val used = read("pair-codes.json")?.let { DqJson.decodeFromString<List<String>>(it) } ?: emptyList()
        if (code in used) return false
        write("pair-codes.json", DqJson.encodeToString((used + code).takeLast(20)))
        return true
    }

    val outboxStore = object : OutboxStore {
        override fun load() = read("outbox.json")
        override fun save(json: String) = write("outbox.json", json)
    }

    private fun read(name: String): String? = File(dir, name).takeIf { it.exists() }?.readText()

    private fun write(name: String, text: String) {
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(text)
        tmp.renameTo(File(dir, name))
    }
}
