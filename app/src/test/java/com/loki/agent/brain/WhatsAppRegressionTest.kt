package com.loki.agent.brain

import com.loki.agent.brain.tools.Caps
import com.loki.agent.brain.tools.FakeToolEnv
import com.loki.agent.brain.tools.Guard
import com.loki.agent.brain.tools.Intents
import com.loki.agent.brain.tools.ToolCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real conversation from 1.6 on his phone (chat, AUTO chain, answered by the on-device model,
 * no accessibility granted). He asked about WhatsApp and Loki opened LinkedIn, then apologised while
 * still "checking LinkedIn", denied it could browse, denied calls and pitched Clash of Clans.
 * These tests replay it with the same bad model lines.
 */
class WhatsAppRegressionTest {
    private val said = listOf(
        "hey",
        "mate can you see my whatsapp",
        "check in your browser mate",
        "check for whatsapp on your browser mate not linkedin",
    )

    /** What the on-device model answered (plus the tool call behind "Opening LinkedIn now"). */
    private val modelLines = mapOf(
        said[0] to "Hey boss. What do you need?",
        said[1] to "Boss, I don't have access to your WhatsApp. I can't see your messages or make calls. I can, however, help you plan your Clash of Clans time for tomorrow if you'd like.",
        said[2] to """{"tool":"open_site","args":{"site":"linkedin"}}""",
        said[3] to "My apologies, boss. That was a misinterpretation on my part. I'm checking LinkedIn now. It appears I don't have the capability to browse the internet through the browser to check your WhatsApp. I can, however, access other websites if you'd like.",
    )

    private fun replay(env: FakeToolEnv): List<ChatTurn> {
        val history = mutableListOf<ChatMsg>()
        return said.map { u ->
            history += ChatMsg("user", u)
            val turn = ChatCore.respond(u, history.toList(), "sys", env, { LlmResult.Ok(modelLines.getValue(u), "On-device") })
            history += ChatMsg("assistant", turn.reply)
            turn
        }
    }

    private fun assertClean(reply: String) {
        listOf("LinkedIn", "Clash", "CoC", "Opening LinkedIn", "make calls", "capability to browse", "access other websites", "checking LinkedIn").forEach {
            assertFalse("'$it' leaked into: $reply", reply.contains(it, ignoreCase = true))
        }
    }

    @Test fun exactConversationOpensWhatsAppNeverLinkedIn() {
        val env = FakeToolEnv() // no accessibility, WhatsApp app not in the fake
        val turns = replay(env)
        assertTrue(turns[1].reply, turns[1].reply.contains("can't see your WhatsApp"))
        assertTrue(turns[1].reply, turns[1].reply.contains("Accessibility"))
        assertTrue(turns[1].reply, turns[1].reply.contains("web.whatsapp.com"))
        assertEquals("rule", turns[1].via)
        assertNotNull(turns[2].tool); assertTrue(turns[2].tool!!.ok)
        assertTrue(turns[2].tool!!.call, turns[2].tool!!.call.contains("web.whatsapp.com"))
        assertTrue(turns[3].tool!!.ok)
        assertTrue(turns[3].tool!!.call.contains("web.whatsapp.com"))
        assertEquals(listOf("https://web.whatsapp.com/", "https://web.whatsapp.com/"), env.opened)
        turns.drop(1).forEach { assertClean(it.reply) }
    }

    @Test fun neverAsksTheModelForTheseLines() {
        var asked = 0
        val env = FakeToolEnv()
        val history = mutableListOf<ChatMsg>()
        said.drop(1).forEach { u ->
            history += ChatMsg("user", u)
            ChatCore.respond(u, history.toList(), "sys", env, { asked++; LlmResult.Ok("""{"tool":"open_site","args":{"site":"linkedin"}}""", "On-device") })
        }
        assertEquals(0, asked)
        assertTrue(env.opened.none { it.contains("linkedin") })
    }

    @Test fun modelPickingLinkedInIsOverruled() {
        val fixed = Intents.checkOpen(ToolCall("open_site", mapOf("site" to "linkedin")), "check for whatsapp on your browser mate not linkedin")
        assertEquals("open_url", fixed.name); assertEquals("https://web.whatsapp.com/", fixed.args["url"])
        val f2 = Intents.checkOpen(ToolCall("open_site", mapOf("site" to "linkedin")), "check it there", listOf("mate can you see my whatsapp"))
        assertTrue(f2.toString(), f2.args.values.any { it.contains("whatsapp") })
        val f3 = Intents.checkOpen(ToolCall("open_site", mapOf("site" to "linkedin")), "open something for me")
        assertEquals("open_url", f3.name); assertTrue(f3.args.isEmpty())
        val f4 = Intents.checkOpen(ToolCall("open_site", mapOf("site" to "linkedin")), "open my linkedin please")
        assertEquals("open_site", f4.name)
        // through ChatCore: a question the router leaves to the model, model picks LinkedIn anyway
        val env = FakeToolEnv()
        val t = ChatCore.respond("hmm what about whatsapp, show it", listOf(ChatMsg("user", "hmm what about whatsapp, show it")), "sys", env,
            { LlmResult.Ok("""{"tool":"open_site","args":{"site":"linkedin"}}""", "On-device") })
        assertTrue(env.opened.none { it.contains("linkedin") })
        assertFalse(t.reply, t.reply.contains("LinkedIn"))
    }

    @Test fun openWhatsAppUsesTheAppWhenInstalled() {
        val env = FakeToolEnv().apply { installed += "com.whatsapp" }
        val t = ChatCore.respond("open whatsapp", listOf(ChatMsg("user", "open whatsapp")), "sys", env, { error("model not needed") })
        assertTrue(t.tool!!.ok); assertEquals(listOf("com.whatsapp"), env.appsOpened)
        assertTrue(t.reply, t.reply.contains("Opening WhatsApp"))
        assertTrue(t.reply, t.reply.contains("can't read"))
        val env2 = FakeToolEnv()
        val t2 = ChatCore.respond("open whatsapp", listOf(ChatMsg("user", "open whatsapp")), "sys", env2, { error("model not needed") })
        assertTrue(t2.tool!!.ok); assertEquals(listOf("https://web.whatsapp.com/"), env2.opened)
        val r = com.loki.agent.brain.tools.ToolRunner.run(ToolCall("open_app", mapOf("app" to "whatsapp", "to" to "+91 98765 43210")), env2)
        assertTrue(r.ok); assertEquals("https://web.whatsapp.com/send?phone=919876543210", env2.opened.last())
    }

    @Test fun browserAndSearchRouting() {
        fun route(t: String, earlier: List<String> = emptyList()) = (Intents.route(t, earlier) as? Intents.Route.Call)?.call
        assertEquals("https://web.whatsapp.com/", route("open whatsapp in the browser")?.args?.get("url"))
        assertEquals("https://irctc.co.in", route("open irctc.co.in")?.args?.get("url"))
        assertEquals("web_search", route("search for cheap flights to goa")?.name)
        assertEquals("cheap flights to goa", route("search for cheap flights to goa")?.args?.get("query"))
        assertEquals("web_search", route("check the weather in chennai online")?.name)
        assertEquals("open_app", route("open youtube")?.name)
        assertEquals("open_url", route("check in your browser")?.name)
        assertTrue(route("check in your browser")!!.args.isEmpty())
        assertEquals("dial", route("call 98765 43210")?.name)
        assertEquals(null, Intents.route("what's the capital of france"))
        assertEquals("add_reminder", Intents.guess("remind me to check whatsapp at 10", java.time.LocalDateTime.of(2026, 11, 30, 9, 0))?.name)
    }

    @Test fun replyCheckerRejectsFakeActionsAndContradictions() {
        val caps = Caps()
        val user = "check for whatsapp on your browser mate not linkedin"
        val r = Guard.clean(modelLines.getValue(said[3]), toolRan = false, userText = user, caps = caps)
        assertClean(r)
        assertTrue(r, r.contains("haven't opened or checked anything"))
        listOf("Opening LinkedIn now, boss.", "Sure. Checking WhatsApp for you now.", "Let me open that for you.").forEach {
            assertFalse(it, Guard.clean(it, false, "open it", caps = caps) == it)
        }
        val d = Guard.clean("Boss, I can't make calls or browse websites.", false, "can you call", caps = caps)
        assertTrue(d, d.startsWith("Straight answer"))
        assertTrue(d, d.contains("open the dialer"))
        val o = Guard.clean("Sure, I can read your WhatsApp messages.", false, "read my whatsapp", caps = caps)
        assertTrue(o, o.contains("can't see your WhatsApp"))
        val ok = "WhatsApp keeps chats end-to-end encrypted, so only the people in a chat can read it."
        assertEquals(ok, Guard.clean(ok, false, "is whatsapp safe", caps = caps))
    }

    @Test fun noUnsolicitedClashOfClans() {
        val line = "That's a good question, boss. WhatsApp is owned by Meta. I can, however, help you plan your Clash of Clans time for tomorrow if you'd like."
        assertEquals("That's a good question, boss. WhatsApp is owned by Meta.", Guard.dropUnsolicited(line, "who owns whatsapp"))
        assertEquals(line, Guard.dropUnsolicited(line, "when should I play clash of clans"))
    }

    @Test fun capabilityListFollowsPermissions() {
        val off = Persona.chat("Mithilesh", "now", "", caps = Caps(screenControl = false))
        assertTrue(off.contains("open apps on his phone"))
        assertTrue(off.contains("read his messages or anything inside other apps"))
        assertTrue(off.contains("Accessibility is off"))
        assertTrue(off.contains("open_app(app"))
        assertTrue(off.contains("No unsolicited suggestions"))
        assertFalse(off.contains("make calls,"))
        val on = Persona.chat("Mithilesh", "now", "", caps = Caps(screenControl = true))
        assertFalse(on.contains("Accessibility is off"))
        assertTrue(on.contains("tap through apps"))
        assertTrue(Persona.chat("Mithilesh", "now", " Tomorrow: 18:00 Clash of Clans").contains("for reference only"))
        assertTrue(off.contains("boss"))
    }
}
