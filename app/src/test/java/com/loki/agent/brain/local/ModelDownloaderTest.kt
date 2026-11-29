package com.loki.agent.brain.local

import com.loki.agent.testutil.FakeHttp
import com.loki.agent.testutil.Resp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest
import kotlin.random.Random

class ModelDownloaderTest {
    @get:Rule val tmp = TemporaryFolder()
    private val data = Random(7).nextBytes(3_000_000)
    private val sha = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    private var dropFirst = false
    private var ignoreRange = false
    private lateinit var server: FakeHttp

    @Before fun start() {
        server = FakeHttp { req ->
            val range = req.headers["range"]
            if (range != null && !ignoreRange) {
                val from = range.removePrefix("bytes=").removeSuffix("-").toInt()
                if (from >= data.size) Resp(416, ByteArray(0))
                else Resp(206, data.copyOfRange(from, data.size), mapOf("Content-Range" to "bytes $from-${data.size - 1}/${data.size}"))
            } else {
                if (dropFirst) { dropFirst = false; Resp(200, data, cutAfter = 1_000_000) } else Resp(200, data)
            }
        }
    }
    @After fun stop() = server.stop()

    @Test fun helpers() {
        assertNull(ModelDownloader.rangeHeader(0))
        assertEquals("bytes=500-", ModelDownloader.rangeHeader(500))
        assertEquals(1000L, ModelDownloader.totalSize(206, "bytes 100-999/1000", 900, 100))
        assertEquals(1000L, ModelDownloader.totalSize(206, null, 900, 100))
        assertEquals(1000L, ModelDownloader.totalSize(200, null, 1000, 0))
        assertNull(ModelDownloader.totalSize(200, null, -1, 0))
    }

    @Test fun downloadsAndChecksTheHash() {
        val dest = tmp.root.resolve("m.gguf")
        var last = 0L
        val r = ModelDownloader("${server.url}/m.gguf", dest, data.size.toLong(), sha).run({ d, _ -> last = d })
        assertTrue(r.toString(), r is DownloadResult.Done)
        assertTrue(dest.readBytes().contentEquals(data))
        assertEquals(data.size.toLong(), last)
        assertFalse(dest.resolveSibling("m.gguf.part").exists())
    }

    @Test fun resumesAfterADrop() {
        dropFirst = true
        val dest = tmp.root.resolve("m.gguf")
        val d = ModelDownloader("${server.url}/m.gguf", dest, data.size.toLong(), sha)
        val first = d.run()
        assertTrue(first.toString(), first is DownloadResult.Failed && first.canResume)
        assertEquals(1_000_000L, d.part.length())
        val second = d.run()
        assertTrue(second.toString(), second is DownloadResult.Done)
        assertEquals("bytes=1000000-", server.requests.last().headers["range"])
        assertTrue(dest.readBytes().contentEquals(data))
    }

    @Test fun serverIgnoringRangeStartsOver() {
        ignoreRange = true
        val dest = tmp.root.resolve("m.gguf")
        val d = ModelDownloader("${server.url}/m.gguf", dest, data.size.toLong(), sha)
        d.part.writeBytes(ByteArray(1234) { 1 }) // junk from an old try
        assertTrue(d.run() is DownloadResult.Done)
        assertTrue(dest.readBytes().contentEquals(data))
    }

    @Test fun badChecksumDeletesTheFile() {
        val dest = tmp.root.resolve("m.gguf")
        val d = ModelDownloader("${server.url}/m.gguf", dest, data.size.toLong(), "00".repeat(32))
        val r = d.run()
        assertTrue(r is DownloadResult.Failed && !r.canResume && r.reason.contains("checksum"))
        assertFalse(dest.exists()); assertFalse(d.part.exists())
    }

    @Test fun wrongSizeIsRefused() {
        val r = ModelDownloader("${server.url}/m.gguf", tmp.root.resolve("m.gguf"), 999L, null).run()
        assertTrue(r.toString(), r is DownloadResult.Failed)
    }

    @Test fun stopKeepsThePartialFile() {
        val dest = tmp.root.resolve("m.gguf")
        var calls = 0
        val d = ModelDownloader("${server.url}/m.gguf", dest, data.size.toLong(), sha)
        val r = d.run(stop = { calls++ > 2 })
        assertEquals(DownloadResult.Stopped, r)
        assertTrue(d.part.length() in 1 until data.size)
        assertTrue(d.run() is DownloadResult.Done)
    }

    @Test fun alreadyCompletePartIsJustVerified() {
        val dest = tmp.root.resolve("m.gguf")
        val d = ModelDownloader("${server.url}/m.gguf", dest, data.size.toLong(), sha)
        d.part.writeBytes(data)
        assertTrue(d.run() is DownloadResult.Done)
        assertTrue(server.requests.isEmpty())
    }

    @Test fun ggufCheck() {
        val f = tmp.root.resolve("x.gguf")
        f.writeBytes("GGUF".toByteArray() + ByteArray(2000))
        assertTrue(ModelDownloader.looksLikeGguf(f))
        f.writeBytes(ByteArray(2000))
        assertFalse(ModelDownloader.looksLikeGguf(f))
    }

    @Test fun presetsLookRight() {
        assertEquals("qwen2.5-3b", ModelPresets.DEFAULT.id)
        ModelPresets.ALL.forEach {
            assertTrue(it.url, it.url.startsWith("https://huggingface.co/") && it.url.endsWith(it.fileName))
            assertEquals(64, it.sha256.length)
            assertTrue(it.sizeBytes in 1_000_000_000L..3_000_000_000L)
        }
    }
}
