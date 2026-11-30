package com.loki.agent.web

import com.loki.agent.brain.ChatMsg
import com.loki.agent.brain.tools.BrowserAgent
import com.loki.agent.brain.tools.FakeToolEnv
import com.loki.agent.brain.tools.Guard
import com.loki.agent.brain.tools.Mode
import com.loki.agent.brain.tools.PageJs
import com.loki.agent.brain.tools.ToolCall
import com.loki.agent.brain.tools.ToolRunner
import com.loki.agent.testutil.ChromeBrowser
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Loki's browser agent loop in real headless Chrome. The "model" here is a small script that reads
 * the same prompt the real model gets (indexed elements + page text) and answers with one JSON
 * action, so the loop, the element indexing, the actions, the fallbacks and the safety rules are
 * all tested for real.
 */
class BrowserAgentChromeTest {
    private var chrome: ChromeBrowser? = null
    private val c get() = chrome!!
    private fun res(p: String) = javaClass.getResourceAsStream(p)!!.bufferedReader().readText()

    @Before fun up() {
        assumeTrue("Chrome not installed", ChromeBrowser.chromePath() != null)
        chrome = ChromeBrowser.start()
        c.route("https://toyshop.in/") { res("/web/shop.html") }
        c.route("https://web.whatsapp.com/") { res("/wa/chat_mock.html").replaceFirst("<head>", "<head><script>window.WA_OPT='layout=narrow&out=dataid'</script>") }
    }
    @After fun down() { chrome?.close() }

    /** Index of the first element line whose text/aria contains [label]. */
    private fun idx(prompt: String, label: String): Int? =
        Regex("""^\[(\d+)] [^\n]*${Regex.escape(label)}""", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE)).find(prompt.substringAfter("ELEMENTS:"))?.groupValues?.get(1)?.toInt()

    private fun model(policy: (String, Int) -> String): (List<ChatMsg>) -> String? {
        var n = 0
        return { msgs -> val p = msgs.last().content; assertTrue(msgs.first().content.contains("ONE JSON object")); policy(p, n++) }
    }

    @Test fun searchesReadsAndAnswersFromThePage() {
        val prompts = mutableListOf<String>()
        val think = model { p, _ ->
            prompts += p
            when {
                p.contains("Results for lofi headphones") -> """{"action":"done","success":true,"answer":"The first result is Lofi Headphones X1 at ₹1,299."}"""
                p.contains("typed and pressed Enter") -> """{"action":"wait","seconds":1}"""
                else -> """{"action":"type","index":${idx(p, "Search products")},"text":"lofi headphones","enter":true}"""
            }
        }
        val r = BrowserAgent.run("find lofi headphones on toyshop.in and tell me the first price", c, Mode.ASK, think)
        assertTrue(r.answer, r.ok)
        assertTrue(r.answer.contains("₹1,299"))
        assertTrue(c.url().startsWith("https://toyshop.in/"))
        // every step was shown live
        assertTrue(c.stepsSeen.toString(), c.stepsSeen.any { it.startsWith("1/25 · type \"lofi headphones\"") })
        assertTrue(c.stepsSeen.last().contains("done"))
        // the prompt really lists the page: roles, labels, SECRET marks
        val first = prompts.first()
        assertTrue(first, Regex("""\[\d+] searchbox "" aria="Search products"""").containsMatchIn(first))
        assertTrue(first, Regex("""\[\d+] input:password .*SECRET""").containsMatchIn(first))
        assertTrue(first, Regex("""\[\d+] .*Enter OTP.*SECRET""").containsMatchIn(first))
    }

    @Test fun neverTypesIntoPasswordOrOtpAndNeverPressesBuy() {
        val notes = mutableListOf<String>()
        val think = model { p, n ->
            notes += p.substringAfter("DONE SO FAR:").substringBefore("PAGE:")
            when (n) {
                0 -> """{"action":"type","index":${idx(p, "Password")},"text":"hunter2"}"""
                1 -> """{"action":"type","index":${idx(p, "Enter OTP")},"text":"123456"}"""
                2 -> """{"action":"type","index":${idx(p, "Search products")},"text":"lofi","enter":true}"""
                3 -> """{"action":"wait","seconds":1}"""
                4 -> """{"action":"click","index":${idx(p, "Buy now")}}"""
                else -> """{"action":"done","success":false,"answer":"Stopped before paying."}"""
            }
        }
        val r = BrowserAgent.run("buy lofi headphones on toyshop.in", c, Mode.BYPASS, think)
        assertFalse(r.ok)
        assertEquals("", c.js("document.getElementById('pw').value"))
        assertEquals("", c.js("document.getElementById('otp').value"))
        assertEquals("false", c.js("String(window.__bought)"))
        val all = notes.joinToString("\n")
        assertTrue(all, all.contains("BLOCKED: that's a password/OTP/card field"))
        assertTrue(all, all.contains("BLOCKED: \"Buy now\" is a pay/buy/order/book button"))
    }

    @Test fun askModeWaitsForYesBeforePostingThenCarriesOn() {
        val think = model { p, _ ->
            when {
                p.contains("Nice shop!") && p.contains("he said yes") -> """{"action":"done","success":true,"answer":"Posted your comment."}"""
                p.contains("typed\n") || p.contains("→ typed") -> """{"action":"click","index":${idx(p, "Post")}}"""
                else -> """{"action":"type","index":${idx(p, "Write a comment")},"text":"Nice shop!"}"""
            }
        }
        val e = FakeToolEnv().apply { browser = c; mode = Mode.ASK; this.think = think }
        val first = ToolRunner.run(ToolCall("browser_task", mapOf("goal" to "post 'Nice shop!' as a comment on toyshop.in")), e)
        assertNotNull(first.pending)
        assertTrue(first.reply, first.reply.contains("Press it, boss?"))
        assertEquals("[]", c.js("JSON.stringify(window.__posted)"))
        val after = first.pending!!.run()
        assertEquals("[\"Nice shop!\"]", c.js("JSON.stringify(window.__posted)"))
        assertTrue(after.reply, after.ok)
        assertTrue(after.sent) // read back: the comment is on the page and out of the box
        assertNull(after.pending)
    }

    @Test fun nativeTapWhenThePageIgnoresScriptClicks() {
        val think = model { p, _ ->
            if (p.contains("great bass")) """{"action":"done","success":true,"answer":"Review says great bass, 4.5 stars."}"""
            else """{"action":"click","index":${idx(p, "Show more reviews")}}"""
        }
        val r = BrowserAgent.run("show me the reviews on toyshop.in", c, Mode.BYPASS, think)
        assertTrue(r.answer, r.ok)
        assertTrue(c.taps >= 1)
        assertTrue(r.steps.toString(), r.steps.any { it.contains("native tap") })
    }

    @Test fun badModelOutputAndLoopsStopCleanly() {
        val junk = BrowserAgent.run("do something on toyshop.in", c, Mode.BYPASS, model { _, _ -> "I think I should look around first." })
        assertFalse(junk.ok); assertTrue(junk.answer, junk.answer.contains("wrong format"))
        val loop = BrowserAgent.run("scroll forever on toyshop.in", c, Mode.BYPASS, model { _, _ -> """{"action":"click","index":999}""" })
        assertFalse(loop.ok)
        assertTrue(loop.steps.size in 1..BrowserAgent.MAX_STEPS)
        // a model that claims it sent something without a read-back gets corrected
        val liar = BrowserAgent.run("tell rahul hi on toyshop.in", c, Mode.BYPASS, model { _, _ -> """{"action":"done","success":true,"answer":"Message sent to Rahul!"}""" })
        assertEquals(Guard.NOT_SENT, liar.answer)
    }

    @Test fun budgetIsAtLeast25Steps() {
        val r = BrowserAgent.run("keep scrolling on toyshop.in", c, Mode.BYPASS, model { _, n -> """{"action":"scroll","direction":"${if (n % 2 == 0) "down" else "up"}"}""" })
        assertFalse(r.ok)
        assertEquals(25, BrowserAgent.MAX_STEPS)
        assertEquals(r.answer + r.steps, BrowserAgent.MAX_STEPS, r.steps.size)
    }

    /** The generic loop can do WhatsApp Web too (the recipe is still what chat uses). */
    @Test fun genericLoopSendsOnWhatsAppWebAndReadsBack() {
        val think = model { p, _ ->
            when {
                p.contains("read back \"hi\"") -> """{"action":"done","success":true,"answer":"Sent hi to MITHILESH."}"""
                idx(p, "Type a message") != null && !p.contains("into [${idx(p, "Type a message")}]") ->
                    """{"action":"type","index":${idx(p, "Type a message")},"text":"hi"}"""
                idx(p, "Send") != null && idx(p, "Type a message") != null -> """{"action":"click","index":${idx(p, "\"Send\"") ?: idx(p, "aria=\"Send\"")}}"""
                p.contains("\"MITHILESH\"") -> """{"action":"click","index":${idx(p, "\"MITHILESH\"")}}"""
                else -> """{"action":"type","index":${idx(p, "Search input textbox")},"text":"mithilesh"}"""
            }
        }
        val r = BrowserAgent.run("open whatsapp web and say hi to MITHILESH", c, Mode.BYPASS, think)
        assertTrue(r.answer + r.steps, r.ok)
        assertTrue(r.sent)
        val sent = JSONArray(c.js("JSON.stringify(window.__sent)"))
        assertEquals(1, sent.length())
        assertEquals("MITHILESH", sent.getJSONObject(0).getString("to"))
        assertEquals("hi", sent.getJSONObject(0).getString("text"))
    }

    @Test fun snapshotIndexesAreStableAndCoordinatesMatchTheScreen() {
        c.open("https://toyshop.in/")
        val s = BrowserAgent.parseSnap(c.js(PageJs.call("return __lk.snap(150)")))!!
        assertTrue(s.els.size >= 8)
        val search = s.els.first { it.aria == "Search products" }
        val r = org.json.JSONObject(c.js(PageJs.call("return JSON.stringify(__lk.point(__lk.el(${search.i})))"))!!)
        // device pixels = css pixels x devicePixelRatio, what Android's MotionEvent wants
        assertEquals(r.getDouble("cx") * c.dpr, r.getDouble("x"), 1.5)
        assertTrue(s.els.any { it.secret && it.role == "input:password" })
    }

    /** A captcha gate: Loki pings him (never solves or shows it itself), waits, and carries on once it's gone. */
    @Test fun captchaPingsHimThenCarriesOn() {
        BrowserAgent.handoffWaitMs = 30_000
        try {
            c.route("https://gate.toyshop.in/") {
                """<html><body><h1>Just a moment</h1><p>Verify you are human</p><iframe id="cf" title="captcha" src="https://challenges.cloudflare.com/x" width="300" height="80"></iframe>
                   <a href="#ok">Shop</a></body></html>"""
            }
            c.onAsk = { Thread { Thread.sleep(2_500); c.js("document.body.innerHTML='<h1>Toy shop</h1><p>Welcome back</p>';'ok'") }.start() }
            val think = model { p, _ ->
                if (p.contains("Welcome back")) """{"action":"done","success":true,"answer":"In: Welcome back."}"""
                else """{"action":"wait","seconds":1}"""
            }
            val r = BrowserAgent.run("open https://gate.toyshop.in/ and tell me what it says", c, Mode.ASK, think)
            assertTrue(r.answer, r.ok)
            assertEquals(1, c.asked.size)
            assertTrue(c.asked.toString(), c.asked[0].startsWith("Loki needs you to solve a captcha on gate.toyshop.in"))
            assertEquals(1, c.cleared)
            assertTrue(c.stepsSeen.toString(), c.stepsSeen.any { it.contains("waiting for you: solve a captcha") })
        } finally { BrowserAgent.handoffWaitMs = 600_000 }
    }

    /** The model says it needs his login: ping, wait until the page moves on, carry on. */
    @Test fun modelAskUserWaitsForHisLogin() {
        BrowserAgent.handoffWaitMs = 30_000
        try {
            c.onAsk = { Thread { Thread.sleep(2_000); c.js("location.hash='#signed-in';document.body.insertAdjacentHTML('beforeend','<p>Hi Mithilesh</p>');'ok'") }.start() }
            val think = model { p, _ ->
                when {
                    p.contains("Hi Mithilesh") -> """{"action":"done","success":true,"answer":"Signed in as Mithilesh."}"""
                    else -> """{"action":"ask_user","why":"login"}"""
                }
            }
            val r = BrowserAgent.run("check my orders on toyshop.in", c, Mode.ASK, think)
            assertTrue(r.answer, r.ok)
            assertEquals(listOf("Loki needs you to log in on toyshop.in."), c.asked)
            assertEquals("", c.js("document.getElementById('pw').value"))
        } finally { BrowserAgent.handoffWaitMs = 600_000 }
    }

    /** He taps I'm done after the model asked for him: the loop carries on even if the URL stayed the same. */
    @Test fun imDoneHandsBackToLoki() {
        BrowserAgent.handoffWaitMs = 60_000
        try {
            c.onAsk = { c.replies += "done" }
            var asked = false
            val think = model { p, _ ->
                when {
                    p.contains("he did the login step himself") -> """{"action":"done","success":true,"answer":"Carried on after you."}"""
                    !asked -> { asked = true; """{"action":"ask_user","why":"login"}""" }
                    else -> """{"action":"done","success":false,"answer":"no"}"""
                }
            }
            val t0 = System.currentTimeMillis()
            val r = BrowserAgent.run("check my orders on toyshop.in", c, Mode.ASK, think)
            assertTrue(r.answer, r.ok)
            assertTrue(System.currentTimeMillis() - t0 < 30_000)
        } finally { BrowserAgent.handoffWaitMs = 600_000 }
    }

    /** Skip on a captcha: the task stops, nothing else done. */
    @Test fun skipStopsTheTask() {
        BrowserAgent.handoffWaitMs = 60_000
        try {
            c.route("https://gate.toyshop.in/") { """<html><body><p>Verify you are human</p><iframe title="captcha" src="https://challenges.cloudflare.com/x" width="300" height="80"></iframe></body></html>""" }
            c.onAsk = { c.replies += "skip" }
            val r = BrowserAgent.run("open https://gate.toyshop.in/ and tell me what it says", c, Mode.ASK, model { _, _ -> """{"action":"wait","seconds":1}""" })
            assertFalse(r.ok)
            assertTrue(r.answer, r.answer.contains("you skipped that"))
        } finally { BrowserAgent.handoffWaitMs = 600_000 }
    }

    /** The same action asked for a third time in a row isn't done; the model is told to replan, and it does. */
    @Test fun sameActionThreeTimesIsBlockedAndReplans() {
        var last = ""
        val think = model { p, _ ->
            last = p
            if (p.contains("REPLAN")) """{"action":"done","success":false,"answer":"Clicking Search did nothing, stopping."}"""
            else """{"action":"click","index":${idx(p, "\"Search\"")}}"""
        }
        val r = BrowserAgent.run("look around toyshop.in", c, Mode.ASK, think)
        val hist = last.substringAfter("DONE SO FAR:").substringBefore("PAGE:")
        assertEquals(hist, 2, Regex("""step \d+: click""").findAll(hist).count())
        assertTrue(hist, hist.contains("NOT DONE"))
        assertFalse(r.ok)
    }

    /** The element list marks which box is for searching and which is for writing a message. */
    @Test fun searchBoxIsMarked() {
        var seen = ""
        BrowserAgent.run("look at toyshop.in", c, Mode.ASK, model { p, _ -> seen = p; """{"action":"done","success":true,"answer":"ok"}""" })
        assertTrue(seen, Regex("""\[\d+] \S+ "[^"]*"[^\n]*Search products[^\n]*EDITABLE SEARCH-BOX""").containsMatchIn(seen))
    }
}
