package com.loki.agent.brain

import com.loki.agent.brain.tools.Intents
import com.loki.agent.brain.tools.ToolCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Every way he asks for a WhatsApp message must give the right person and his exact words. */
class WaTextTest {
    companion object {
        /** His two exact messages from the 1.7.1 phone test. */
        val HIS_171 = listOf(
            "send a message on whatsapp to mithilesh saying, welcome home mate" to ("mithilesh" to "welcome home mate"),
            "no no on your browser open whatsapp and search for contact mithilesh and text him welcome home" to ("mithilesh" to "welcome home"),
        )
        val VARIANTS = listOf(
            "send a message to mithilesh saying welcome home mate" to ("mithilesh" to "welcome home mate"),
            "send a whatsapp message to mithilesh: welcome home mate" to ("mithilesh" to "welcome home mate"),
            "message to mithilesh: welcome home" to ("mithilesh" to "welcome home"),
            "msg to mithilesh welcome home" to ("mithilesh" to "welcome home"),
            "whatsapp mithilesh that I reached home" to ("mithilesh" to "I reached home"),
            "text mithilesh saying welcome home" to ("mithilesh" to "welcome home"),
            "tell mithilesh that dinner is ready" to ("mithilesh" to "dinner is ready"),
            "message mithilesh telling him to call me" to ("mithilesh" to "to call me"),
            "send welcome home to mithilesh on whatsapp" to ("mithilesh" to "welcome home"),
            "say good night to amma on whatsapp" to ("amma" to "good night"),
            "send mithilesh a message saying see you at 6" to ("mithilesh" to "see you at 6"),
            "can you text Mithilesh Kodali on whatsapp, I'm running late" to ("Mithilesh Kodali" to "I'm running late"),
            "ping rahul on whatsapp with the message meeting moved to 4" to ("rahul" to "meeting moved to 4"),
            "please send a message on whatsapp to mithilesh with welcome home" to ("mithilesh" to "welcome home"),
            "open whatsapp and send mithilesh a message saying welcome home" to ("mithilesh" to "welcome home"),
            "on your browser send a whatsapp to mithilesh saying \"welcome home\"" to ("mithilesh" to "welcome home"),
            "find mithilesh on whatsapp and message him hello there" to ("mithilesh" to "hello there"),
            "wish happy birthday to rahul college on whatsapp" to ("rahul college" to "happy birthday"),
            "send a text on whatsapp to my friend mithilesh saying, welcome back" to ("mithilesh" to "welcome back"),
            "whatsapp to mithilesh: are you home?" to ("mithilesh" to "are you home?"),
            "yeah mate can you send a message on whatsapp on your browser to mithilesh which greets him welcome to India" to ("mithilesh" to "Welcome to India!"),
            "search for mithilesh and send him welcome home mate on whatsapp" to ("mithilesh" to "welcome home mate"),
        )
    }

    private fun check(m: String, want: Pair<String, String>) =
        assertEquals(m, ToolCall("whatsapp_message", linkedMapOf("to" to want.first, "text" to want.second)), Intents.message(m))

    @Test fun hisExactMessages() = HIS_171.forEach { (m, w) -> check(m, w) }
    @Test fun twentyPlusPhrasings() { assert(VARIANTS.size >= 20); VARIANTS.forEach { (m, w) -> check(m, w) } }
    /** Routing: every one of them goes to the WhatsApp recipe, never to a generic browser_task. */
    @Test fun allRouteToTheRecipe() = (HIS_171 + VARIANTS).forEach { (m, w) ->
        val r = Intents.route(m)
        assertEquals(m, Intents.Route.Call(ToolCall("whatsapp_message", linkedMapOf("to" to w.first, "text" to w.second))), r)
    }

    @Test fun notMessages() {
        listOf("open whatsapp", "what's on my agenda today", "tell me a joke", "search lofi on youtube", "send it", "message").forEach {
            assertNull(it, Intents.message(it))
        }
    }
}
