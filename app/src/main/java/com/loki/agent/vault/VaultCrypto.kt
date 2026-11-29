package com.loki.agent.vault

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-GCM helpers. Works with Android Keystore keys and plain keys, because the
 * cipher picks its own IV and we store it in front of the ciphertext.
 * Blob format: [ivLen][iv][ciphertext+tag]
 */
object VaultCrypto {
    private const val TRANSFORM = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128
    private val MAGIC = "LOKIVAULT1".toByteArray()
    const val DEFAULT_ITERATIONS = 210_000
    private val random = SecureRandom()

    fun seal(key: SecretKey, plain: ByteArray): ByteArray {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key)
        val iv = c.iv
        val ct = c.doFinal(plain)
        return byteArrayOf(iv.size.toByte()) + iv + ct
    }

    fun open(key: SecretKey, blob: ByteArray): ByteArray {
        require(blob.size > 17) { "data too short" }
        val ivLen = blob[0].toInt()
        require(ivLen in 12..16) { "bad iv length" }
        val iv = blob.copyOfRange(1, 1 + ivLen)
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return c.doFinal(blob, 1 + ivLen, blob.size - 1 - ivLen)
    }

    fun newDataKey(): SecretKey {
        val b = ByteArray(32).also { random.nextBytes(it) }
        return SecretKeySpec(b, "AES")
    }

    fun keyFromBytes(b: ByteArray): SecretKey = SecretKeySpec(b, "AES")

    fun deriveKey(pass: CharArray, salt: ByteArray, iterations: Int): SecretKey {
        val spec = PBEKeySpec(pass, salt, iterations, 256)
        try {
            val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return SecretKeySpec(raw, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    /** Backup file: MAGIC | salt(16) | iterations(int) | sealed blob */
    fun exportBackup(pass: CharArray, plain: ByteArray, iterations: Int = DEFAULT_ITERATIONS): ByteArray {
        require(pass.size >= 8) { "Passphrase must be at least 8 characters" }
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val key = deriveKey(pass, salt, iterations)
        val body = seal(key, plain)
        return ByteBuffer.allocate(MAGIC.size + 16 + 4 + body.size)
            .put(MAGIC).put(salt).putInt(iterations).put(body).array()
    }

    /** Throws if the file isn't a Loki backup or the passphrase is wrong. */
    fun importBackup(pass: CharArray, data: ByteArray): ByteArray {
        require(data.size > MAGIC.size + 20 && data.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
            "Not a Loki vault backup"
        }
        val buf = ByteBuffer.wrap(data)
        buf.position(MAGIC.size)
        val salt = ByteArray(16).also { buf.get(it) }
        val iterations = buf.int
        require(iterations in 10_000..5_000_000) { "Backup header looks damaged" }
        val body = ByteArray(buf.remaining()).also { buf.get(it) }
        return open(deriveKey(pass, salt, iterations), body)
    }
}
