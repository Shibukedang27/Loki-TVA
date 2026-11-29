package com.loki.agent.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.VisibleForTesting
import com.loki.agent.vault.VaultCrypto
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Key/value store where every value is encrypted with an AES key that lives in the
 * Android Keystore (no user auth needed, so background code can read it).
 * Used for API keys and the owner number.
 */
class SecureStore(context: Context) {
    private val prefs = context.getSharedPreferences("secure_values", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun get(name: String): String {
        memoryOverride?.let { return it[name] ?: "" }
        val stored = prefs.getString(name, null) ?: return ""
        return try {
            String(VaultCrypto.open(key(), Base64.decode(stored, Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (e: Exception) {
            ""
        }
    }

    fun put(name: String, value: String) {
        memoryOverride?.let { if (value.isEmpty()) it.remove(name) else it[name] = value; return }
        if (value.isEmpty()) {
            prefs.edit().remove(name).apply(); return
        }
        val blob = VaultCrypto.seal(key(), value.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(name, Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
    }

    companion object {
        private const val ALIAS = "loki_secure_prefs"

        /** Only for JVM tests, where there is no Android Keystore. Always null in the app. */
        @VisibleForTesting
        internal var memoryOverride: MutableMap<String, String>? = null
    }
}
