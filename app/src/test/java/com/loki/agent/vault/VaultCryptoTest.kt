package com.loki.agent.vault

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import javax.crypto.AEADBadTagException

class VaultCryptoTest {
    @Test fun sealAndOpen() {
        val key = VaultCrypto.newDataKey()
        val plain = "hunter2 and more".toByteArray()
        val blob = VaultCrypto.seal(key, plain)
        assertFalse(String(blob).contains("hunter2"))
        assertArrayEquals(plain, VaultCrypto.open(key, blob))
    }

    @Test fun freshIvEachTime() {
        val key = VaultCrypto.newDataKey()
        assertNotEquals(VaultCrypto.seal(key, byteArrayOf(1)).toList(), VaultCrypto.seal(key, byteArrayOf(1)).toList())
    }

    @Test fun tamperIsDetected() {
        val key = VaultCrypto.newDataKey()
        val blob = VaultCrypto.seal(key, "secret".toByteArray())
        blob[blob.size - 1] = (blob[blob.size - 1].toInt() xor 1).toByte()
        try { VaultCrypto.open(key, blob); fail("should throw") } catch (e: AEADBadTagException) { }
    }

    @Test fun wrongKeyFails() {
        val blob = VaultCrypto.seal(VaultCrypto.newDataKey(), "secret".toByteArray())
        try { VaultCrypto.open(VaultCrypto.newDataKey(), blob); fail("should throw") } catch (e: AEADBadTagException) { }
    }

    @Test fun backupRoundTrip() {
        val entries = listOf(
            VaultEntry(title = "GitHub", username = "me", password = "p@ss word ✓", url = "github.com", notes = "2fa on"),
            VaultEntry(title = "Bank", password = "1234"),
        )
        val data = VaultCrypto.exportBackup("correct horse".toCharArray(), VaultCodec.encode(entries), iterations = 20_000)
        val back = VaultCodec.decode(VaultCrypto.importBackup("correct horse".toCharArray(), data))
        assertEquals(entries, back)
    }

    @Test fun backupWrongPassphrase() {
        val data = VaultCrypto.exportBackup("correct horse".toCharArray(), "x".toByteArray(), iterations = 20_000)
        try { VaultCrypto.importBackup("wrong horse".toCharArray(), data); fail("should throw") } catch (e: AEADBadTagException) { }
    }

    @Test fun backupRejectsJunkAndShortPass() {
        try { VaultCrypto.importBackup("whatever1".toCharArray(), ByteArray(100)); fail() } catch (e: IllegalArgumentException) { }
        try { VaultCrypto.exportBackup("short".toCharArray(), ByteArray(1)); fail() } catch (e: IllegalArgumentException) { }
    }

    @Test fun mergeKeepsNewest() {
        val a = VaultEntry(id = "1", title = "A", password = "old", updated = 1)
        val a2 = a.copy(password = "new", updated = 2)
        val b = VaultEntry(id = "2", title = "B", updated = 1)
        val merged = VaultCodec.merge(listOf(a2), listOf(a, b))
        assertEquals(2, merged.size)
        assertEquals("new", merged.first { it.id == "1" }.password)
    }

    @Test fun generator() {
        repeat(50) {
            val p = PasswordGenerator.generate(16)
            assertEquals(16, p.length)
            assertTrue(p.any { it.isUpperCase() } && p.any { it.isLowerCase() } && p.any { it.isDigit() } && p.any { !it.isLetterOrDigit() })
        }
        val digitsOnly = PasswordGenerator.generate(8, upper = false, lower = false, symbols = false)
        assertTrue(digitsOnly.all { it.isDigit() })
        assertNotEquals(PasswordGenerator.generate(), PasswordGenerator.generate())
        try { PasswordGenerator.generate(10, false, false, false, false); fail() } catch (e: IllegalArgumentException) { }
    }
}
