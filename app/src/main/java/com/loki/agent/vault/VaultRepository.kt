package com.loki.agent.vault

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Password vault storage.
 * - entries are encrypted with a random data key (AES-256-GCM)
 * - the data key is wrapped by a Keystore key that needs fingerprint / screen lock
 *   in the last 30 seconds, so the file is useless without unlocking the phone
 * - while unlocked the data key sits in memory only; lock() drops it
 */
class VaultRepository(context: Context) {
    private val dir = File(context.filesDir, "vault").apply { mkdirs() }
    private val wrappedKeyFile = File(dir, "key.bin")
    private val dataFile = File(dir, "vault.bin")
    private var dataKey: SecretKey? = null

    var entries: List<VaultEntry> = emptyList()
        private set
    val isUnlocked get() = dataKey != null

    /** Make sure the Keystore key exists. Throws if the phone has no screen lock. */
    fun prepareKey() {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (ks.containsAlias(ALIAS)) return
        val b = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(false)
        if (Build.VERSION.SDK_INT >= 30) {
            b.setUserAuthenticationParameters(AUTH_SECONDS, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
        } else {
            @Suppress("DEPRECATION")
            b.setUserAuthenticationValidityDurationSeconds(AUTH_SECONDS)
        }
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(b.build()) }.generateKey()
    }

    private fun keystoreKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return ks.getKey(ALIAS, null) as SecretKey
    }

    /** Call right after a successful BiometricPrompt. */
    fun unlockAfterAuth() {
        prepareKey()
        val ksKey = keystoreKey()
        val dk = if (!wrappedKeyFile.exists()) {
            val k = VaultCrypto.newDataKey()
            wrappedKeyFile.writeBytes(VaultCrypto.seal(ksKey, k.encoded))
            k
        } else {
            VaultCrypto.keyFromBytes(VaultCrypto.open(ksKey, wrappedKeyFile.readBytes()))
        }
        entries = if (dataFile.exists()) VaultCodec.decode(VaultCrypto.open(dk, dataFile.readBytes())) else emptyList()
        dataKey = dk
    }

    fun lock() {
        dataKey = null
        entries = emptyList()
    }

    fun upsert(e: VaultEntry) {
        val updated = e.copy(updated = System.currentTimeMillis())
        save(entries.filterNot { it.id == e.id } + updated)
    }

    fun delete(id: String) = save(entries.filterNot { it.id == id })

    fun exportBackup(pass: CharArray): ByteArray {
        check(isUnlocked) { "Vault is locked" }
        return VaultCrypto.exportBackup(pass, VaultCodec.encode(entries))
    }

    /** Returns how many entries the backup had. */
    fun importBackup(pass: CharArray, data: ByteArray): Int {
        check(isUnlocked) { "Vault is locked" }
        val incoming = VaultCodec.decode(VaultCrypto.importBackup(pass, data))
        save(VaultCodec.merge(entries, incoming))
        return incoming.size
    }

    private fun save(list: List<VaultEntry>) {
        val dk = dataKey ?: throw IllegalStateException("Vault is locked")
        val sorted = list.sortedBy { it.title.lowercase() }
        val tmp = File(dir, "vault.tmp")
        tmp.writeBytes(VaultCrypto.seal(dk, VaultCodec.encode(sorted)))
        if (!tmp.renameTo(dataFile)) { dataFile.delete(); tmp.renameTo(dataFile) }
        entries = sorted
    }

    companion object {
        private const val ALIAS = "loki_vault_wrap"
        private const val AUTH_SECONDS = 30
    }
}
