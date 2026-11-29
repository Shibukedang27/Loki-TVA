package com.loki.agent.brain.local

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

sealed class DownloadResult {
    data class Done(val file: File) : DownloadResult()
    data class Failed(val reason: String, val canResume: Boolean) : DownloadResult()
    object Stopped : DownloadResult()
}

/**
 * Downloads a big file to "<dest>.part", picking up where it left off (HTTP Range), then checks
 * the size and SHA-256 and renames it to [dest]. Blocking, run it on a worker thread.
 */
class ModelDownloader(
    private val url: String,
    private val dest: File,
    private val expectedSize: Long? = null,
    private val sha256: String? = null,
    private val connectMs: Int = 15_000,
    private val readMs: Int = 30_000,
) {
    val part = File(dest.path + ".part")

    fun run(progress: (done: Long, total: Long) -> Unit = { _, _ -> }, stop: () -> Boolean = { false }): DownloadResult {
        dest.parentFile?.mkdirs()
        var have = if (part.exists()) part.length() else 0L
        if (expectedSize != null && have > expectedSize) { part.delete(); have = 0 }
        if (expectedSize != null && have == expectedSize) return finish(progress)

        val conn = try {
            (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = connectMs
                readTimeout = readMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "LokiAgent")
                rangeHeader(have)?.let { setRequestProperty("Range", it) }
            }
        } catch (e: Exception) {
            return DownloadResult.Failed("bad URL", false)
        }
        try {
            val code = try { conn.responseCode } catch (e: Exception) {
                return DownloadResult.Failed("no connection (${e.javaClass.simpleName})", true)
            }
            val append = when (code) {
                206 -> true
                200 -> false              // server ignored the range: start again
                416 -> return finish(progress) // nothing left to send, check what we have
                else -> return DownloadResult.Failed("HTTP $code", code >= 500)
            }
            if (!append) have = 0
            val total = totalSize(code, conn.getHeaderField("Content-Range"), conn.contentLengthLong, have) ?: expectedSize ?: -1L
            if (expectedSize != null && total > 0 && total != expectedSize)
                return DownloadResult.Failed("server says the file is $total bytes, expected $expectedSize", false)
            FileOutputStream(part, append).use { out ->
                conn.inputStream.use { inp ->
                    val buf = ByteArray(256 * 1024)
                    var done = have
                    var lastReport = 0L
                    while (true) {
                        if (stop()) return DownloadResult.Stopped
                        val n = try { inp.read(buf) } catch (e: Exception) {
                            return DownloadResult.Failed("connection dropped at ${done / 1_000_000} MB", true)
                        }
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (done - lastReport > 4_000_000) { progress(done, total); lastReport = done }
                    }
                    progress(done, total)
                }
            }
        } finally {
            conn.disconnect()
        }
        return finish(progress)
    }

    private fun finish(progress: (Long, Long) -> Unit): DownloadResult {
        val len = part.length()
        if (expectedSize != null && len < expectedSize) return DownloadResult.Failed("download incomplete", true)
        if (expectedSize != null && len > expectedSize) { part.delete(); return DownloadResult.Failed("file too big, deleted it", false) }
        if (!sha256.isNullOrBlank()) {
            val got = sha256Of(part)
            if (!got.equals(sha256, ignoreCase = true)) {
                part.delete()
                return DownloadResult.Failed("checksum did not match, deleted the file", false)
            }
        }
        if (dest.exists()) dest.delete()
        if (!part.renameTo(dest)) return DownloadResult.Failed("could not rename the finished file", false)
        progress(len, len)
        return DownloadResult.Done(dest)
    }

    companion object {
        fun rangeHeader(have: Long): String? = if (have > 0) "bytes=$have-" else null

        /** Full size from "Content-Range: bytes 100-999/1000", or from Content-Length on a 200. */
        fun totalSize(code: Int, contentRange: String?, contentLength: Long, have: Long): Long? {
            if (code == 206) {
                contentRange?.substringAfterLast('/')?.trim()?.toLongOrNull()?.let { return it }
                return if (contentLength >= 0) have + contentLength else null
            }
            return if (contentLength >= 0) contentLength else null
        }

        fun sha256Of(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            RandomAccessFile(f, "r").use { r ->
                val buf = ByteArray(1 shl 20)
                while (true) { val n = r.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        /** A file we can use: ends in .gguf and starts with the GGUF magic bytes. */
        fun looksLikeGguf(f: File): Boolean {
            if (!f.isFile || f.length() < 1024) return false
            val head = ByteArray(4)
            f.inputStream().use { if (it.read(head) != 4) return false }
            return String(head, Charsets.US_ASCII) == "GGUF"
        }
    }
}
