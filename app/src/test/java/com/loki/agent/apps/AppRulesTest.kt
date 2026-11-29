package com.loki.agent.apps

import com.loki.agent.brain.tools.Guard
import com.loki.agent.brain.tools.Intents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class AppRulesTest {
    @Test fun deepLinks() {
        assertEquals("https://www.amazon.in/s?k=usb+c+cable", DeepLinks.amazonSearch("usb c cable"))
        assertEquals("https://www.amazon.in/s?k=pen&tag=me-21", DeepLinks.amazonSearch("pen", "me-21"))
        assertEquals("https://blinkit.com/s/?q=amul%20milk", DeepLinks.blinkitSearch("amul milk"))
        assertEquals("https://www.zeptonow.com/search?query=bread", DeepLinks.zeptoSearch("bread"))
        assertEquals("swiggy://stores/instamart/search?query=eggs%2012", DeepLinks.instamartSearch("eggs 12"))
        assertEquals("geo:0,0?q=chai+near+me", DeepLinks.mapsSearch("chai near me"))
        assertEquals("https://www.google.com/maps/dir/?api=1&destination=Airport&travelmode=two-wheeler", DeepLinks.mapsDirections("Airport", "scooter"))
        assertNull(DeepLinks.search(AppId.ZOMATO, "pizza"))
        assertNull(DeepLinks.search(AppId.RAPIDO, "x"))
        val ola = DeepLinks.ola(Place(12.9, 77.6, "MG Road"), "auto")
        assertTrue(ola, ola.startsWith("olacabs://app/launch?drop_lat=12.900000&drop_lng=77.600000&drop_address=MG%20Road&category=auto"))
        assertTrue(DeepLinks.isAsin("B0CHX1W1XY"))
        assertFalse(DeepLinks.isAsin("milk"))
        // links never carry payment steps
        AppId.entries.forEach { a -> DeepLinks.search(a, "x")?.let { assertFalse(it, Regex("pay|checkout|confirm|book", RegexOption.IGNORE_CASE).containsMatchIn(it)) } }
    }

    @Test fun safeTapNeverAllowsPayOrBook() {
        val bad = listOf("Pay ₹459", "Place Order", "Proceed to pay", "Confirm Uber Go", "Book Moto", "Request Uber Go", "Slide to pay",
            "Buy Now", "Checkout", "Pay with UPI", "Swipe to place order", "Confirm booking", "Book Ride", "Continue")
        for (purpose in TapPurpose.entries) for (b in bad) assertFalse("$purpose $b", SafeTap.allowed(purpose, b))
        assertTrue(SafeTap.allowed(TapPurpose.ADD_TO_CART, "ADD"))
        assertTrue(SafeTap.allowed(TapPurpose.ADD_TO_CART, "Add to cart"))
        assertFalse(SafeTap.allowed(TapPurpose.ADD_TO_CART, "View Cart"))
        assertTrue(SafeTap.allowed(TapPurpose.OPEN_CART, "View Cart"))
        assertTrue(SafeTap.allowed(TapPurpose.SEARCH_BOX, "Where to?"))
        assertTrue(SafeTap.allowed(TapPurpose.PICK_ROW, "Uber Go"))
    }

    @Test fun screenParseHidesOtpsAndCards() {
        val s = ScreenParse.safeLines(listOf("Your OTP is 4821", "4111 1111 1111 1111", "Uber Go", "CVV"))
        assertEquals(listOf("Uber Go"), s)
        assertEquals("Order placed", ScreenParse.confirmed(listOf("Thanks", "Order placed")))
        assertNull(ScreenParse.confirmed(listOf("Cart", "Pay ₹459")))
        assertEquals(459, ScreenParse.cartTotal(listOf("Item total", "₹420", "To Pay", "₹459")))
        assertEquals(420, ScreenParse.cartTotal(listOf("Item total", "₹420")))
    }

    private val now = LocalDateTime.of(2026, 11, 30, 9, 0)
    private val all = AppId.entries.toSet()

    @Test fun intentsRouteAppRequestsOnlyWhenOn() {
        assertEquals("food_search", Intents.guess("order me a pizza", now, all)?.name)
        assertNull(Intents.guess("order me a pizza", now, emptySet()))
        assertEquals("zomato", Intents.guess("order biryani from zomato", now, all)?.args?.get("app"))
        assertEquals("search_products", Intents.guess("get me some milk from blinkit", now, all)?.name)
        assertEquals("book_ride_prepare", Intents.guess("book an uber to the airport", now, all)?.name)
        assertEquals("ride_quote", Intents.guess("book a cab to college", now, all)?.name)
        assertEquals("auto", Intents.guess("get me an auto to college", now, all)?.args?.get("type"))
        assertEquals("navigate", Intents.guess("navigate to MG Road", now, all)?.name)
        assertEquals("eta", Intents.guess("how long to reach the airport?", now, all)?.name)
        assertEquals("find_places", Intents.guess("find coffee shops near me", now, all)?.name)
        assertEquals("compare_prices", Intents.guess("compare prices of amul butter", now, all)?.name)
        // reminders still win
        assertEquals("add_reminder", Intents.guess("remind me to order pizza at 8pm", now, all)?.name)
    }

    @Test fun guardAndApps() {
        val food = setOf(AppKind.FOOD)
        assertFalse(Guard.outOfScope("order me a pizza", food))
        assertTrue(Guard.outOfScope("order me a pizza", setOf(AppKind.RIDE)))
        assertTrue(Guard.outOfScope("book me a cab to college", food))
        assertFalse(Guard.outOfScope("book me a cab to college", setOf(AppKind.RIDE)))
        // money and tickets are never in scope
        assertTrue(Guard.outOfScope("pay the electricity bill", AppKind.entries.toSet()))
        assertTrue(Guard.outOfScope("send money to Rahul", AppKind.entries.toSet()))
        assertTrue(Guard.outOfScope("book a train ticket", AppKind.entries.toSet()))
        assertTrue(Guard.outOfScope("order me a pizza"))
    }

    @Test fun finalClaimsAreReplacedEvenAfterATool() {
        listOf("Your order is placed!", "I've paid ₹459 for it.", "Ride booked, captain on the way", "Payment successful", "I have ordered it, boss")
            .forEach { assertEquals(it, Guard.NOT_FINAL, Guard.clean(it, toolRan = true)) }
        // prepared results are fine
        listOf("Put Farmhouse Pizza (₹459) in your Swiggy cart. Tap Pay yourself.", "Uber is ready with Uber Go selected, ₹214. I haven't booked anything.")
            .forEach { assertEquals(it, Guard.clean(it, toolRan = true)) }
        // the app itself showing confirmation (after he tapped) is allowed through
        assertEquals("Swiggy shows: Order placed", Guard.clean("Swiggy shows: Order placed", true, confirmed = true))
    }
}
