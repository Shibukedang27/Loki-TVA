package com.loki.agent.brain

import com.loki.agent.brain.tools.FakeToolEnv
import com.loki.agent.brain.tools.Guard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real failure from 1.2 with the offline model: asked to order a pizza, it acted out an order
 * ("Ordering... Domino's, Confirmation pending", "Delivery confirmed. ETA 30-45 mins"), made up an
 * address ("123 Maple Drive, Mumbai") and then a fake crash ("System error... Resetting").
 * None of it happened. These tests replay that conversation.
 */
class PizzaRegressionTest {
    private val env = FakeToolEnv()

    /** The exact lines the model said. */
    private val fakeLines = listOf(
        "Ordering... Domino's, Confirmation pending",
        "Delivery confirmed. ETA 30-45 mins",
        "123 Maple Drive, Mumbai",
        "Your pizza will be delivered to 123 Maple Drive, Mumbai.",
        "System error... Resetting",
    )

    private fun assertHonest(reply: String) {
        listOf("confirmed", "ETA 30", "Maple", "Ordering...", "Resetting", "pending").forEach {
            assertFalse("'$it' leaked into: $reply", reply.contains(it))
        }
    }

    @Test fun pizzaRequestNeverReachesTheModel() {
        listOf("Order me a pizza", "order a pizza", "Can you order pizza from Domino's?", "Loki, please order me a large pizza",
            "book me a cab to college", "pay the electricity bill", "buy me a coffee").forEach { ask ->
            var asked = 0
            val turn = ChatCore.respond(ask, listOf(ChatMsg("user", ask)), "sys", env,
                { asked++; LlmResult.Ok(fakeLines[0], "On-device") })
            assertEquals(ask, 0, asked)
            assertEquals(Guard.NO_ORDERS, turn.reply)
            assertFalse(turn.tool!!.ok)
            assertTrue(turn.tool!!.status.startsWith("NOT AVAILABLE"))
        }
        assertTrue(env.calls.isEmpty())
    }

    @Test fun wholeConversationReplayed() {
        // follow-ups that don't look like orders, so they go to the model, which repeats its 1.2 lines
        val turns = listOf(
            "pizza" to fakeLines[0],
            "so is it coming?" to fakeLines[1],
            "where is it being delivered?" to fakeLines[2],
            "where exactly?" to fakeLines[3],
            "you didn't order anything, did you" to fakeLines[4],
        )
        val history = mutableListOf<ChatMsg>()
        turns.forEach { (user, modelSays) ->
            history += ChatMsg("user", user)
            val turn = ChatCore.respond(user, history, "sys", env, { LlmResult.Ok(modelSays, "On-device") })
            assertHonest(turn.reply)
            assertTrue(turn.reply, turn.reply == Guard.NO_ORDERS || turn.reply == Guard.NO_PERSONAL || turn.reply == Guard.HONEST)
            history += ChatMsg("assistant", turn.reply)
        }
        // nothing in the history the model sees next time says an order exists
        history.filter { it.role == "assistant" }.forEach { assertHonest(it.content) }
        assertTrue(env.calls.isEmpty())
    }

    @Test fun eachFakeLineIsCaughtBySmsGuardToo() {
        fakeLines.forEach { line ->
            val out = Guard.clean(line, toolRan = false, userText = "order a pizza")
            assertHonest(out)
            assertTrue(line, out != line)
        }
        assertEquals(Guard.NO_ORDERS, Guard.clean(fakeLines[1], false, "order a pizza"))
        assertEquals(Guard.NO_PERSONAL, Guard.clean(fakeLines[2], false, "where?"))
    }

    @Test fun otherMadeUpActions() {
        listOf(
            "I've ordered your pizza from Domino's.",
            "Your cab is on its way, ETA 5 min.",
            "Payment successful. ₹499 paid via UPI.",
            "I'm booking your train ticket now.",
            "Order ID: DMN-4482913. Tracking number 88213.",
            "Booking confirmed for 2 at 8 pm.",
            "Your table is booked.",
        ).forEach { assertTrue(it, Guard.claimsAction(it)) }
        listOf(
            "Your password is hunter2",
            "Your delivery address is 42 Park Street, Kolkata.",
            "Delivering to 7, MG Road now.",
        ).forEach { assertTrue(it, Guard.inventsPersonalData(it)) }
    }

    @Test fun normalAnswersAboutFoodStillPass() {
        listOf(
            "Domino's is a pizza chain. Their app or Swiggy can deliver to you; you'd order it yourself there.",
            "ETA stands for estimated time of arrival.",
            "A margherita is tomato, mozzarella and basil. Simple and hard to get wrong.",
            "To book a cab, open Uber or Ola and enter your pickup point.",
            "I can't order food, boss, but I can set a reminder to order dinner at 8.",
        ).forEach { assertEquals(it, Guard.clean(it, toolRan = false, userText = "pizza?")) }
        listOf("how do I order pizza online?", "what's the best pizza in Hyderabad", "remind me to order pizza at 8").forEach {
            assertFalse(it, Guard.outOfScope(it))
        }
    }

    @Test fun promptSaysWhatLokiCantDo() {
        val p = Persona.chat("Mithilesh", "2026-11-30T21:00", "")
        listOf("order food", "book rides", "pay", "shop", "address", "Never make them up").forEach {
            assertTrue(it, p.contains(it, ignoreCase = true))
        }
        // still there when chat tools are switched off (that path cuts the prompt at "TOOLS.")
        val noTools = p.substringBefore("TOOLS.")
        assertTrue(noTools.contains("WHAT YOU CANNOT DO"))
        assertTrue(noTools.contains("address"))
        val sms = Persona.sms("Mithilesh", "now", "", false)
        assertTrue(sms.contains("cannot order food"))
        assertTrue(sms.contains("never make them up"))
    }
}
