package com.loki.agent.brain

import com.loki.agent.apps.AppId
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.7 removed the phone-app tools: switching apps on in old settings changes nothing. */
class PersonaAppsTest {
    @Test fun noShoppingToolsEvenWithOldAppSettings() {
        listOf(emptySet(), AppId.entries.toSet()).forEach { apps ->
            val p = Persona.chat("Mithilesh", "now", "", apps = apps)
            assertTrue(p.contains("There is no food, ride, payment or shopping tool"))
            assertFalse(p.contains("food_search(") || p.contains("book_ride_prepare(") || p.contains("navigate(") || p.contains("open_app("))
            assertTrue(p.contains("pay or send money, place an order, confirm a booking"))
        }
    }

    @Test fun botsOnlySeeTheirTools() {
        val p = Persona.chat("Mithilesh", "now", "", tools = setOf("add_reminder", "browser_task"), voice = "Study Buddy, one of Loki's bots. Patient.")
        assertTrue(p.contains("add_reminder(") && p.contains("browser_task("))
        assertFalse(p.contains("plan_pins(") || p.contains("whatsapp_message(") || p.contains("post_next_pin("))
        assertTrue(p.startsWith("You are Study Buddy"))
        assertFalse(p.contains("boss"))
    }
}
