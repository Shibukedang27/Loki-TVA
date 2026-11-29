package com.loki.agent.brain

import com.loki.agent.apps.AppId
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonaAppsTest {
    @Test fun noAppsMeansNoShoppingToolsAndTheOldRefusal() {
        val p = Persona.chat("Mithilesh", "now", "")
        assertTrue(p.contains("There is no food, ride, payment or shopping tool"))
        assertFalse(p.contains("food_search"))
    }

    @Test fun appsOnAddToolsButKeepTheLastTapRule() {
        val p = Persona.chat("Mithilesh", "now", "", apps = setOf(AppId.SWIGGY, AppId.UBER, AppId.MAPS))
        assertTrue(p.contains("food_search(") && p.contains("book_ride_prepare(") && p.contains("navigate("))
        assertFalse(p.contains("compare_prices("))
        assertTrue(p.contains("The final Pay / Place order / Book tap is always his"))
        assertTrue(p.contains("pay or send money, place an order, confirm a booking"))
        assertFalse(p.contains("book rides or cabs"))
        assertTrue(p.contains("shop or buy anything"))
    }

    @Test fun botsOnlySeeTheirTools() {
        val p = Persona.chat("Mithilesh", "now", "", apps = AppId.entries.toSet(), tools = setOf("add_reminder", "navigate"), voice = "Study Buddy, one of Loki's bots. Patient.")
        assertTrue(p.contains("add_reminder(") && p.contains("navigate("))
        assertFalse(p.contains("plan_pins(") || p.contains("food_search(") || p.contains("post_next_pin("))
        assertTrue(p.startsWith("You are Study Buddy"))
        assertFalse(p.contains("boss"))
    }
}
