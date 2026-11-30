package com.loki.agent.release

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * Loki is shareable: the built APK must hold none of the original owner's personal details. Scans every file
 * inside each built APK (dex, resources.arsc, XML, assets, native libs) as ASCII and UTF-16, case-insensitively.
 * Skips when no APK is built yet, unless -PrequireApk=true (CI runs it after assembling).
 */
class ApkPrivacyScanTest {
    private val banned = listOf("mithilesh", "kodali", "hyderabad", "jbiet", "shibukedang", "mithilesh200510")

    private fun apks(): List<File> {
        val roots = listOf(File("build/outputs/apk"), File("app/build/outputs/apk"))
        return roots.filter { it.isDirectory }.flatMap { r -> r.walkTopDown().filter { it.isFile && it.name.endsWith(".apk") }.toList() }
    }

    private fun lower(b: ByteArray): ByteArray = ByteArray(b.size) { i -> val c = b[i]; if (c in 'A'.code.toByte()..'Z'.code.toByte()) (c + 32).toByte() else c }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || hay.size < needle.size) return -1
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    @Test fun builtApkHasNoPersonalData() {
        val list = apks()
        if (System.getProperty("loki.requireApk") == "true") assertTrue("no APK built to scan", list.isNotEmpty())
        assumeTrue("no APK built yet", list.isNotEmpty())
        val hits = mutableListOf<String>()
        for (apk in list) ZipFile(apk).use { z ->
            for (e in z.entries()) {
                if (e.isDirectory) continue
                val data = lower(z.getInputStream(e).use { it.readBytes() })
                for (w in banned) {
                    val ascii = w.toByteArray(Charsets.US_ASCII)
                    val utf16 = w.toByteArray(Charsets.UTF_16LE)
                    if (indexOf(data, ascii) >= 0 || indexOf(data, utf16) >= 0) hits += "${apk.name}:${e.name}: $w"
                }
            }
        }
        assertTrue("personal data in the APK:\n" + hits.joinToString("\n"), hits.isEmpty())
    }
}
