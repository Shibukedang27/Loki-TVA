package com.loki.agent.apps

import com.loki.agent.brain.ChatCore
import com.loki.agent.brain.ChatMsg
import com.loki.agent.brain.LlmResult
import com.loki.agent.brain.tools.FakeToolEnv
import com.loki.agent.brain.tools.Guard
import com.loki.agent.brain.tools.ToolCall
import com.loki.agent.brain.tools.ToolResult
import com.loki.agent.brain.tools.ToolRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppToolsTest {
    private val app = FakeAppEnv()
    private fun run(name: String, vararg a: Pair<String, String>): ToolResult {
        val r = AppTools.run(ToolCall(name, mapOf(*a)), app)
        assertFalse("reply claims a final step: ${r.reply}", Guard.claimsFinal(r.reply))
        return r
    }

    private val milkBlinkit = listOf("Search results", "Amul Taaza Toned Milk", "500 ml", "₹27", "ADD", "Mother Dairy Toned Milk", "500 ml", "₹28", "ADD")
    private val milkZepto = listOf("Amul Taaza Toned Milk", "500 ml", "₹26", "₹29", "ADD")
    private val pizzaSwiggy = listOf("Domino's Pizza", "30-35 mins", "Farmhouse Pizza", "₹459", "ADD", "Margherita Pizza", "₹239", "ADD")
    private val uberFares = listOf("Choose a ride", "Uber Go", "3 min away", "₹214", "Moto", "2 min away", "₹89", "Premier", "₹276")

    @Test fun searchUsesTheLinkAndReadsPrices() {
        app.screens[AppId.BLINKIT] = milkBlinkit
        val r = run("search_products", "query" to "milk", "store" to "blinkit")
        assertTrue(r.ok)
        assertEquals("https://blinkit.com/s/?q=milk", app.opened.single().second)
        assertEquals(2, r.lines.size)
        assertTrue(r.lines[0].contains("₹27"))
        assertTrue(app.taps.isEmpty())
        assertNull(r.card)
    }

    @Test fun switchedOffAppIsRefused() {
        app.on = setOf(AppId.ZEPTO)
        val r = run("search_products", "query" to "milk", "store" to "blinkit")
        assertFalse(r.ok)
        assertTrue(r.reply.contains("switched off"))
        assertTrue(app.opened.isEmpty())
    }

    @Test fun nothingOnMeansNoAppTools() {
        app.on = emptySet()
        val r = run("food_search", "query" to "pizza")
        assertFalse(r.ok)
        assertTrue(app.opened.isEmpty() && app.launched.isEmpty())
    }

    @Test fun noEnvAtAll() {
        assertFalse(AppTools.run(ToolCall("navigate", mapOf("to" to "college")), null).ok)
    }

    @Test fun comparePicksTheCheapest() {
        app.on = setOf(AppId.BLINKIT, AppId.ZEPTO)
        app.screens[AppId.BLINKIT] = milkBlinkit
        app.screens[AppId.ZEPTO] = milkZepto
        val r = run("compare_prices", "query" to "amul taaza milk")
        assertTrue(r.ok)
        assertTrue(r.reply, r.reply.startsWith("Cheapest for \"amul taaza milk\": Zepto"))
        assertTrue(r.lines[0].contains("₹26"))
        assertTrue(app.taps.isEmpty())
    }

    @Test fun compareNeedsTheHelper() {
        app.helper = false
        assertTrue(run("compare_prices", "query" to "milk").status.contains("ACCESSIBILITY"))
    }

    @Test fun addToCartOnlyCountsWhenTheCartChanges() {
        app.screens[AppId.BLINKIT] = milkBlinkit
        app.onTap = { _, p, _, _ -> if (p == TapPurpose.ADD_TO_CART) milkBlinkit + listOf("1 item", "View Cart") else null }
        val r = run("add_to_cart", "store" to "blinkit", "item" to "amul taaza milk")
        assertTrue(r.reply, r.ok)
        assertNotNull(r.card)
        assertEquals("Pay", r.card!!.action)
        assertEquals(1, app.cards.size)
        assertTrue(r.reply.contains("tap Pay yourself"))
        assertTrue(app.taps.single().startsWith("BLINKIT:ADD_TO_CART:ADD"))
    }

    @Test fun addToCartThatDidNothingIsNotReportedAsDone() {
        app.screens[AppId.BLINKIT] = milkBlinkit
        val r = run("add_to_cart", "store" to "blinkit", "item" to "amul taaza milk")
        assertFalse(r.ok)
        assertTrue(r.status.startsWith("UNVERIFIED"))
        assertNull(r.card)
    }

    @Test fun addToCartWithoutAMatchTapsNothing() {
        app.screens[AppId.BLINKIT] = milkBlinkit
        val r = run("add_to_cart", "store" to "blinkit", "item" to "dark chocolate")
        assertFalse(r.ok)
        assertTrue(app.taps.isEmpty())
    }

    @Test fun amazonAsinUsesTheOfficialAddPage() {
        val r = run("add_to_cart", "store" to "amazon", "item" to "B0CHX1W1XY", "qty" to "2")
        assertTrue(r.ok)
        assertTrue(app.opened.single().second.contains("ASIN.1=B0CHX1W1XY&Quantity.1=2"))
        assertTrue(r.status.startsWith("PREPARED"))
    }

    @Test fun foodSearchUsesTheDefaultApp() {
        app.screens[AppId.SWIGGY] = pizzaSwiggy
        val r = run("food_search", "query" to "pizza")
        assertTrue(r.ok)
        assertTrue(app.opened.single().second.startsWith("https://www.swiggy.com/search?query=pizza"))
        assertTrue(r.reply.contains("Nothing is ordered"))
    }

    @Test fun zomatoHasNoLinkSoItTypes() {
        app.screens[AppId.ZOMATO] = pizzaSwiggy
        val r = run("food_search", "query" to "pizza", "app" to "zomato")
        assertTrue(r.ok)
        assertEquals(listOf(AppId.ZOMATO), app.launched)
        assertEquals(AppId.ZOMATO to "pizza", app.typed.single())
    }

    @Test fun rideQuoteReadsFaresAndBooksNothing() {
        app.on = setOf(AppId.UBER)
        app.screens[AppId.UBER] = uberFares
        val r = run("ride_quote", "to" to "college")
        assertTrue(r.ok)
        assertTrue(r.reply, r.reply.contains("Uber Moto at ₹89"))
        assertTrue(app.opened.single().second.startsWith("https://m.uber.com/ul/?action=setPickup&pickup=my_location&dropoff[latitude]=12.970000"))
        assertTrue(app.taps.isEmpty())
    }

    @Test fun ridePrepareSelectsButNeverBooks() {
        app.screens[AppId.UBER] = uberFares + listOf("Choose Uber Go", "Book Uber Go")
        val r = run("book_ride_prepare", "app" to "uber", "to" to "college", "type" to "uber go")
        assertTrue(r.ok)
        assertEquals("Book", r.card!!.action)
        assertTrue(app.taps.single().contains("PICK_ROW:Uber Go"))
        assertTrue(app.taps.none { it.contains("Book", ignoreCase = true) && !it.startsWith("BLOCKED") })
        assertTrue(r.reply.contains("haven't booked"))
    }

    @Test fun rideWithoutHelperJustOpensTheApp() {
        app.helper = false
        val r = run("book_ride_prepare", "app" to "rapido", "to" to "college")
        assertTrue(r.ok)
        assertEquals(listOf(AppId.RAPIDO), app.launched)
        assertTrue(r.reply.contains("I don't book"))
    }

    @Test fun mapsLinks() {
        assertTrue(run("navigate", "to" to "MG Road", "mode" to "walk").ok)
        assertEquals("google.navigation:q=MG+Road&mode=w", app.opened.last().second)
        app.screens[AppId.MAPS] = listOf("25 min", "(8.2 km)", "Fastest route")
        val r = run("eta", "to" to "college")
        assertEquals("OK · 25 min · 8.2 km", r.status)
    }

    @Test fun missingArgs() {
        assertTrue(run("navigate").status.startsWith("BAD ARGS"))
        assertTrue(run("search_products", "query" to "x").status.startsWith("BAD ARGS"))
    }

    @Test fun toolRunnerRoutesAppTools() {
        val env = FakeToolEnv().apply { apps = app }
        assertTrue(ToolRunner.run(ToolCall("navigate", mapOf("to" to "college")), env).ok)
        assertFalse(ToolRunner.run(ToolCall("navigate", mapOf("to" to "college")), FakeToolEnv()).ok)
        assertTrue("navigate" in ToolRunner.ALL)
    }

    @Test fun specOnlyListsAppsThatAreOn() {
        val s = AppTools.spec(setOf(AppId.MAPS))
        assertTrue(s.contains("navigate("))
        assertFalse(s.contains("ride_quote") || s.contains("add_to_cart"))
        assertEquals("", AppTools.spec(emptySet()))
    }

    @Test fun chatOrderPizzaWithSwiggyOnSearchesInsteadOfRefusing() {
        app.screens[AppId.SWIGGY] = pizzaSwiggy
        val env = FakeToolEnv().apply { apps = app }
        var asked = 0
        val t = ChatCore.respond("order me a pizza", listOf(ChatMsg("user", "order me a pizza")), "sys", env, { asked++; LlmResult.Ok("x", "m") })
        assertEquals(0, asked)
        assertTrue(t.tool!!.call.contains("food_search"))
        assertTrue(t.reply.contains("Nothing is ordered"))
    }

    @Test fun modelClaimingAnOrderAfterAToolIsStillCaught() {
        val env = FakeToolEnv().apply { apps = app }
        val t = ChatCore.runTool(ToolCall("navigate", mapOf("to" to "x y")), env, null, null) {
            ToolResult(true, "OK", "Done boss, I've placed your order and paid ₹459.")
        }
        assertEquals(Guard.NOT_FINAL, t.reply)
    }
}
