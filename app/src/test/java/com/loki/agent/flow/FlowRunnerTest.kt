package com.loki.agent.flow

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Pretend browser: knows which selectors exist and records what got clicked and typed. */
class FakePage(val present: MutableSet<String> = mutableSetOf(), val texts: MutableSet<String> = mutableSetOf()) : Page {
    val loaded = mutableListOf<String>()
    val typed = StringBuilder()
    var clicks = 0
    var uploaded: String? = null
    var jsAnswer: String = "true"
    private val strArgs = Regex(""""((?:[^"\\]|\\.)*)"""")

    private fun args(code: String) = strArgs.findAll(code).map { org.json.JSONArray("[\"${it.groupValues[1]}\"]").getString(0) }.toList()
    private fun has(sel: String, text: String) =
        (sel.isEmpty() || sel in present) && (text.isEmpty() || text.lowercase() in texts) && !(sel.isEmpty() && text.isEmpty())

    override fun js(code: String, timeoutMs: Long): String? = when {
        code == "document.readyState" -> "complete"
        code.startsWith("__loki.find(") -> { val a = args(code); if (has(a[0], a[1])) "y" else "n" }
        code.contains("__loki.click(e)") -> { val a = args(code); if (has(a[0], a[1])) { clicks++; "ok" } else "nf" }
        code.contains("__loki.focus(e)") -> if (args(code)[0] in present) "ok" else "nf"
        code.startsWith("__loki.insert(") -> { typed.append(args(code)[0]); "null" }
        code.startsWith("__loki.changed") -> "ok"
        code.startsWith("window.__lokiFile=") -> "ok"
        code.startsWith("__loki.upload(") -> { uploaded = args(code)[1]; "ok" }
        code.startsWith("(function(){") -> jsAnswer
        else -> "null"
    }
    override fun load(url: String) { loaded += url }
    override fun url() = loaded.lastOrNull() ?: ""
}

class FlowRunnerTest {
    companion object { val HOSTS = listOf("pinterest.com") }

    private var fakeNow = 0L
    private val slept = mutableListOf<Long>()
    private fun runner(page: Page) = FlowRunner(
        page, HOSTS, sleep = { slept += it; fakeNow += it }, clock = { fakeNow }, random = Random(7)
    )
    private fun job(steps: String, vars: Map<String, String> = emptyMap()) =
        FlowJob("j1", "Pin 1", FlowParser.parseSteps(JSONArray(steps)), vars)

    @Test fun fullPinFlowRuns() {
        val page = FakePage(mutableSetOf("input[type=file]", "#title", "#desc", "button"), mutableSetOf("publish"))
        val r = runner(page).run(job("""[
          {"do":"open","url":"https://www.pinterest.com/pin-creation-tool/"},
          {"do":"wait","sel":["#nope","input[type=file]"]},
          {"do":"upload","sel":"input[type=file]"},
          {"do":"type","sel":["#missing","#title"],"text":"{{title}}"},
          {"do":"type","sel":"#desc","text":"Nice stand. #ad"},
          {"do":"click","sel":"button","text":"Publish"}
        ]""", mapOf("title" to "Origami Stand", "image_b64" to "AAAA", "image_name" to "p.jpg")))
        assertTrue(r.error, r.ok)
        assertEquals(6, r.step)
        assertEquals(listOf("https://www.pinterest.com/pin-creation-tool/"), page.loaded)
        assertEquals("Origami StandNice stand. #ad", page.typed.toString())
        assertEquals("p.jpg", page.uploaded)
        assertEquals(1, page.clicks)
    }

    @Test fun typingIsSlowAndInChunks() {
        val page = FakePage(mutableSetOf("#t"))
        runner(page).run(job("""[{"do":"type","sel":"#t","text":"abcdefghijklmnopqrstuvwxyz"}]"""))
        assertEquals("abcdefghijklmnopqrstuvwxyz", page.typed.toString())
        // at least one pause per 3 letters, each 60 ms or more
        val typingPauses = slept.filter { it in 60..220 }
        assertTrue("pauses: $slept", typingPauses.size >= 26 / 3)
    }

    @Test fun missingElementFailsWithStepNumber() {
        val page = FakePage(mutableSetOf("#a"))
        val r = runner(page).run(job("""[{"do":"wait","sel":"#a"},{"do":"click","sel":"#gone","timeout":5}]"""))
        assertFalse(r.ok)
        assertEquals(2, r.step)
        assertTrue(r.error, r.error.contains("not found: #gone"))
        assertTrue("waited about 5 s", fakeNow >= 5_000)
    }

    @Test fun optionalStepsAreSkipped() {
        val page = FakePage(mutableSetOf("#a"))
        val r = runner(page).run(job("""[{"do":"click","sel":"#gone","timeout":2,"optional":true},{"do":"click","sel":"#a"}]"""))
        assertTrue(r.error, r.ok)
        assertEquals(1, page.clicks)
    }

    @Test fun refusesUrlsOutsideAllowList() {
        val page = FakePage()
        val r = runner(page).run(job("""[{"do":"open","url":"https://example.com/steal"}]"""))
        assertFalse(r.ok)
        assertTrue(r.error.contains("url not allowed"))
        assertTrue(page.loaded.isEmpty())
    }

    @Test fun uploadNeedsImage() {
        val page = FakePage(mutableSetOf("input[type=file]"))
        val r = runner(page).run(job("""[{"do":"upload","sel":"input[type=file]"}]"""))
        assertEquals("upload: no image in job", r.error)
    }

    @Test fun jsCheck() {
        val page = FakePage()
        page.jsAnswer = "false"
        assertFalse(runner(page).run(job("""[{"do":"js","code":"return false"}]""")).ok)
        page.jsAnswer = "\"fine\""
        assertTrue(runner(page).run(job("""[{"do":"js","code":"return 'fine'"}]""")).ok)
    }

    @Test fun humanGapsBetweenSteps() {
        val page = FakePage()
        runner(page).run(job("""[{"do":"sleep","min":1,"max":1},{"do":"sleep","min":1,"max":1}]"""))
        // 1 s, then the gap between steps (0.8-2.5 s), then 1 s
        assertEquals(3, slept.size)
        assertTrue(slept[1] in 800..2500)
    }
}
