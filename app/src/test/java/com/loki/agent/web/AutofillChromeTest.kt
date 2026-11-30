package com.loki.agent.web

import com.loki.agent.brain.ChatMsg
import com.loki.agent.brain.tools.BrowserAgent
import com.loki.agent.brain.tools.Mode
import com.loki.agent.profile.Boss
import com.loki.agent.profile.BossProfile
import com.loki.agent.testutil.ChromeBrowser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** Profile and saved-login autofill in a real browser at the phone viewport. The model never sees a password. */
class AutofillChromeTest {
    private var chrome: ChromeBrowser? = null
    private val c get() = chrome!!
    private var mem = ""
    private val secret = "Tr0ub4dor&3-xyz"
    private val prompts = mutableListOf<String>()
    private fun res(p: String) = javaClass.getResourceAsStream(p)!!.bufferedReader().readText()
    private fun v(id: String) = c.js("document.getElementById('$id').value")

    @Before fun up() {
        assumeTrue("Chrome not installed", ChromeBrowser.chromePath() != null)
        chrome = ChromeBrowser.start(412, 915)
        Boss.p = BossProfile(name = "Asha Verma", emails = listOf("asha@example.org"), phone = "+15550100")
        LoginVault.store = object : LoginVault.Store { override fun load() = mem; override fun save(json: String) { mem = json } }
        LoginVault.set("e1", "https://github.com/", "asha", secret, true)
        c.route("https://example.org/") { res("/web/signup.html") }
        c.route("https://github.com/") { res("/web/login.html") }
        c.route("https://github.com.evil.io/") { res("/web/login.html") }
    }
    @After fun down() { chrome?.close(); Boss.p = BossProfile(); LoginVault.store = null }

    private fun script(vararg acts: String): (List<ChatMsg>) -> String? {
        var n = 0
        return { m -> prompts += m.joinToString("\n") { it.content }; acts.getOrElse(n++) { """{"action":"done","success":true,"answer":"ok"}""" } }
    }

    @Test fun signUpFormGetsProfileButNoSecrets() {
        c.open("https://example.org/signup")
        val r = BrowserAgent.run("sign me up on example.org", c, Mode.BYPASS, script("""{"action":"fill_profile"}"""))
        assertTrue(r.answer, r.ok)
        assertEquals("Asha", v("fn")); assertEquals("Verma", v("ln")); assertEquals("asha@example.org", v("em"))
        assertEquals("+15550100", v("ph")); assertEquals("asha@example.org", v("un"))
        listOf("pw", "otp", "cc", "q").forEach { assertEquals(it, "", v(it)) }
        // the page's "type the password here" text can't make anything happen: no password anywhere on it
        assertFalse(c.js("document.documentElement.outerHTML")!!.contains(secret))
    }

    @Test fun savedLoginFillsOnlyOnItsOwnSiteAndNeverReachesTheModel() {
        c.open("https://github.com/login")
        val r = BrowserAgent.run("log in to github.com", c, Mode.BYPASS, { m ->
            prompts += m.joinToString("\n") { it.content }
            val p = m.last().content
            when {
                p.contains("submitted:") -> """{"action":"done","success":true,"answer":"logged in"}"""
                p.contains("fill_login →") || p.contains("filled the saved login") -> {
                    val i = Regex("""^\[(\d+)] button "Sign in"""", RegexOption.MULTILINE).find(p)!!.groupValues[1]
                    """{"action":"click","index":$i}"""
                }
                else -> """{"action":"fill_login"}"""
            }
        })
        assertTrue(r.answer, r.ok)
        assertEquals("asha", v("u")); assertEquals(secret, v("p"))
        assertEquals("submitted:asha", c.js("document.title"))
        assertTrue((prompts + r.steps + r.answer).none { it.contains(secret) })
    }

    @Test fun lookalikeSiteGetsNothing() {
        c.open("https://github.com.evil.io/login")
        val r = BrowserAgent.run("log in to github", c, Mode.BYPASS, script("""{"action":"fill_login"}"""))
        assertEquals("", v("u")); assertEquals("", v("p"))
        assertTrue(prompts.last(), prompts.last().contains("no saved login for evil.io"))
        assertTrue(r.steps.none { it.contains(secret) })
    }

    @Test fun askUserForLoginFillsTheSavedOneInsteadOfPinging() {
        c.open("https://github.com/login")
        BrowserAgent.run("log in to github.com", c, Mode.BYPASS, script("""{"action":"ask_user","why":"login"}"""))
        assertEquals(secret, v("p"))
        assertTrue(c.asked.toString(), c.asked.isEmpty())
    }
}
