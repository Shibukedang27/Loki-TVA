package com.loki.agent.profile

import com.loki.agent.brain.Persona
import com.loki.agent.web.Domains
import com.loki.agent.web.LoginVault
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ProfileAndDomainsTest {
    private val sample = BossProfile(name = "Asha Verma", callMe = "chief", emails = listOf("asha@example.org"), phone = "+15550100",
        selfChat = "Asha (You)", city = "Pune", nicknames = "mom = Amma\nbro: Ravi Verma", never = "post on LinkedIn\nemail my professors")

    @Before fun up() { Boss.p = BossProfile(); mem = "" ; LoginVault.store = object : LoginVault.Store { override fun load() = mem; override fun save(json: String) { mem = json } } }
    @After fun down() { Boss.p = BossProfile(); LoginVault.store = null }
    private var mem = ""

    @Test fun freshInstallHasNoPersonalData() {
        val p = BossProfile()
        assertTrue(p.isEmpty); assertEquals("boss", p.address); assertEquals("", p.name)
        val prompt = Persona.chat("", "now", "")
        assertTrue(prompt, prompt.contains("the owner's personal assistant"))
        assertTrue(prompt.contains("haven't filled in their profile"))
    }

    @Test fun profileGoesIntoThePrompt() {
        Boss.p = sample
        val prompt = Persona.chat("", "now", "")
        assertTrue(prompt.contains("You are Loki, Asha Verma's personal assistant"))
        assertTrue(prompt.contains("Call them \"chief\""))
        assertTrue(prompt.contains("City: Pune"))
        assertTrue(prompt.contains("NEVER DO THESE: post on LinkedIn; email my professors"))
    }

    @Test fun addressReplacesBoss() {
        assertEquals("Done, chief. Chief, it's set.", sample.address("Done, boss. Boss, it's set."))
        assertEquals("Done, boss.", BossProfile().address("Done, boss."))
        assertEquals("embossed", sample.address("embossed"))
    }

    @Test fun nicknamesAndSelfChat() {
        assertEquals("Amma", sample.nickname("Mom")); assertEquals("Ravi Verma", sample.nickname("bro")); assertNull(sample.nickname("dad"))
        assertEquals("Asha (You)", sample.selfChatName()); assertEquals("Asha Verma", sample.copy(selfChat = "").selfChatName())
    }

    @Test fun jsonRoundTrip() = assertEquals(sample, BossProfile.fromJson(sample.toJson()))

    @Test fun registrableDomains() {
        assertEquals("google.com", Domains.registrable("accounts.google.com"))
        assertEquals("bbc.co.uk", Domains.registrable("www.bbc.co.uk"))
        assertEquals("irctc.co.in", Domains.registrable("www.irctc.co.in"))
        assertNull(Domains.registrable("co.uk")); assertNull(Domains.registrable("192.168.1.5")); assertNull(Domains.registrable("localhost"))
        assertNull(Domains.registrable("gооgle.com")) // Cyrillic o's
    }

    @Test fun savedLoginOnlyOnItsExactSite() {
        assertTrue(Domains.sameSite("https://accounts.github.com/login", "github.com"))
        assertTrue(Domains.sameSite("https://github.com/login", "https://www.github.com/"))
        listOf("http://github.com/login", "https://github.com.evil.io/login", "https://g1thub.com/login", "https://githubb.com/",
            "https://evil.io/?next=github.com", "https://xn--github-xyz.com/", "https://github.co/").forEach {
            assertFalse(it, Domains.sameSite(it, "github.com"))
        }
        assertFalse(Domains.sameSite("https://alice.github.io/", "https://bob.github.io/"))
    }

    @Test fun loginVaultAllowAndRevoke() {
        assertTrue(LoginVault.set("e1", "https://github.com/login", "asha", "s3cret!", true))
        assertEquals("asha", LoginVault.forUrl("https://github.com/session")?.username)
        assertNull(LoginVault.forUrl("https://github.com.evil.io/"))
        assertNull(LoginVault.forUrl("http://github.com/"))
        assertFalse(LoginVault.set("e2", "not a site", "x", "y", true))
        LoginVault.set("e1", "", "", "", false)
        assertNull(LoginVault.forUrl("https://github.com/session"))
    }
}

class OldActionNeverClaimedTest {
    /** 1.7.2 on his phone: after a real send, an unrelated message got "I’ve sent the WhatsApp message to …" (curly apostrophe). */
    @Test fun curlyApostropheClaimsAreCaught() {
        val t = com.loki.agent.brain.tools.Guard.clean("I\u2019ve sent the WhatsApp message to Rahul.", toolRan = false, userText = "what's the weather like")
        org.junit.Assert.assertFalse(t, t.contains("sent the WhatsApp"))
        org.junit.Assert.assertTrue(com.loki.agent.brain.tools.Guard.claimsSent("Message\u2019s sent"))
    }

    /** The model copying the last send from history doesn't send again; it asks first. */
    @Test fun modelRepeatingTheLastSendAsksFirst() {
        val call = com.loki.agent.brain.tools.ToolCall("whatsapp_message", linkedMapOf("to" to "Rahul", "text" to "welcome home"))
        com.loki.agent.brain.LastTask.store = null
        com.loki.agent.brain.LastTask.remember(call, com.loki.agent.brain.tools.ToolResult(true, "SENT · delivered", "Sent", sent = true))
        com.loki.agent.brain.ChatCore.pending = null
        var ran = 0
        val turn = com.loki.agent.brain.ChatCore.respond("how are you doing today", listOf(com.loki.agent.brain.ChatMsg("user", "how are you doing today")), "sys",
            com.loki.agent.brain.tools.FakeToolEnv(), { com.loki.agent.brain.LlmResult.Ok("""{"tool":"whatsapp_message","args":{"to":"Rahul","text":"welcome home"}}""", "test") }) { ran++; error("must not run") }
        org.junit.Assert.assertEquals(0, ran)
        org.junit.Assert.assertTrue(turn.reply, turn.reply.contains("already went earlier"))
        org.junit.Assert.assertNotNull(turn.confirm)
        com.loki.agent.brain.LastTask.clear(); com.loki.agent.brain.ChatCore.pending = null
    }
}
