package deciqueue.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import deciqueue.v1.StateStore
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** AES-GCM key in AndroidKeystore: the app's state never sits in plain text on disk. */
object Vault {
    private const val ALIAS = "deciqueue-state"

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

/**
 * The engine's state (connection keys and tokens, cards, outbox) in one file
 * of the app's private directory, sealed by the Keystore key.
 */
class SealedStateStore(context: Context) : StateStore {
    private val file = File(context.filesDir, "state.sealed")

    override fun load(): String? = file.takeIf { it.exists() }?.let { runCatching { Vault.open(it.readText()) }.getOrNull() }

    @Synchronized
    override fun save(json: String) {
        val tmp = File(file.parentFile, "state.sealed.tmp")
        tmp.writeText(Vault.seal(json))
        tmp.renameTo(file)
    }
}

/** Small settings in plain text: nothing secret. */
class Prefs(context: Context) {
    private val prefs = context.getSharedPreferences("deciqueue", Context.MODE_PRIVATE)

    var relay: String
        get() = prefs.getString("relay", null) ?: BuildConfig.RELAY_URL
        set(value) = prefs.edit().putString("relay", value).apply()
}
