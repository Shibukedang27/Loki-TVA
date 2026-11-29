package com.loki.agent.brain.tools

/**
 * Stops the model from claiming it did things it didn't. If no tool ran and the reply says
 * "reminder set", "I've booked", "access granted" and so on, the reply is swapped for an honest one.
 */
object Guard {
    private val I = RegexOption.IGNORE_CASE

    /** Replies that say something was done (or is being done) when only a tool can do it. */
    private val CLAIMS = listOf(
        Regex("""\b(reminders?|alarms?|alerts?)\s+(?:is\s+|are\s+|has been\s+|have been\s+)?(set|saved|added|scheduled|created|updated)\b""", I),
        Regex("""\bI(?:'ve| have| just| already)?\s+(?:already\s+|just\s+|now\s+)?(set|added|scheduled|booked|sent|posted|ordered|placed|emailed|texted|messaged|called|cancelled|canceled|deleted|created|saved|opened|paid|transferred|uploaded|purchased|bought|reserved|confirmed|turned on|turned off)\b""", I),
        Regex("""\bI(?:'m| am)\s+(?:now\s+)?(ordering|booking|placing|paying|sending|buying|purchasing|reserving|calling|emailing|texting|transferring)\b""", I),
        Regex("""\b(access granted|booking confirmed|order (?:placed|confirmed|received)|payment (?:done|sent|successful|confirmed|complete)|email (?:sent|has been sent)|message sent|pin (?:posted|scheduled))\b""", I),
        Regex("""\b(order|booking|delivery|payment|reservation|ride|cab|table|ticket|purchase|transaction)\s+(?:is\s+|has been\s+|was\s+)?(placed|confirmed|booked|complete[d]?|successful|on (?:its|the) way|en route|dispatched|scheduled|pending|processing|in progress)\b""", I),
        Regex("""\b(confirmation|delivery|payment) (?:is )?(pending|confirmed|in progress)\b""", I),
        Regex("""\bETA\s*[:\-]?\s*(?:is\s+|of\s+|about\s+|~\s*)?\d""", I),
        Regex("""\b(order|tracking|booking|transaction|reference)\s*(?:id|number|no\.?|#|ref)\s*(?:is\s+)?[:#]?\s*[A-Z0-9-]*\d""", I),
        Regex("""\b(out for delivery|arriving in \d+|will (?:arrive|be delivered) in \d+|your (?:food|order|pizza|cab|ride|driver) (?:is|will)\b)""", I),
        Regex("""^\s*(ordering|booking|placing order|processing|paying|sending|connecting to|contacting)\b[^.!?\n]{0,40}(\.\.\.|…)""", I),
        Regex("""\b(system error|resetting|rebooting|restarting (?:my )?systems?|systems? (?:reset|reboot)|error code \w+)\b""", I),
        Regex("""^\s*(done|all set|sorted|consider it done|on it)\b[.!,]""", I),
        Regex("""\b(added (?:it |them )?to (?:your |the )?(?:cart|basket)|(?:cart|basket) (?:is )?(?:ready|updated|filled)|ride (?:is )?(?:selected|ready|booked)|captain (?:is )?(?:on the way|coming))\b""", I),
    )

    /** Final-step claims (ordered / paid / booked). Only the app itself showing it counts as proof. */
    private val FINAL = Regex(
        """\b(order(?:ed)?\s+(?:is\s+|has been\s+)?(?:placed|confirmed)|(?:i|we)(?:'ve| have)?\s+(?:ordered|paid|booked|placed)|payment (?:done|successful|complete)|""" +
            """ride (?:is )?(?:booked|confirmed)|booking confirmed|order placed|paid (?:₹|rs))""", I)

    /** True when [text] says an order / payment / booking happened. */
    fun claimsFinal(text: String) = FINAL.containsMatchIn(text)

    /** Personal details the model has no way of knowing; if they show up, it made them up. */
    private val INVENTED = listOf(
        // "123 Maple Drive", "45, MG Road", "12 Park Street"
        Regex("""\b\d{1,5}[a-z]?,?\s+(?:[A-Z][a-zA-Z]+\s+){1,3}(Drive|Street|St\.?|Road|Rd\.?|Lane|Ln\.?|Avenue|Ave\.?|Boulevard|Blvd|Nagar|Colony|Marg|Layout|Cross|Main|Sector)\b"""),
        Regex("""\b(your|his|the delivery|delivery|home|billing|shipping) address(?: is| on file| we have)?\s*[:\-]?\s*\d""", I),
        Regex("""\b(your|his) (password|passcode|pin|otp|cvv|card number|upi pin|aadhaar|pan)\s+(?:is|=|:)\s*\S""", I),
        Regex("""\b(delivering|deliver(?:ed)?|shipping|sending it) to\s+\d{1,5}\s""", I),
    )

    const val HONEST = "I haven't actually done that, boss. I only act through my tools: reminders, your agenda, " +
        "pins, images, Loki Browser and job updates. Tell me which one you want and I'll run it for real."

    const val NO_ORDERS = "I can't do that, boss. I have no food, ride, payment or shopping tools switched on, so nothing was ordered, " +
        "booked or paid, and there's no confirmation or ETA. I can set a reminder for it, or you can switch on the apps in " +
        "CONFIG → Apps so I can find it and fill the cart for you to pay."

    const val NO_PERSONAL = "I don't know that detail, boss, and I won't make it up. If you want me to use your address " +
        "or anything personal, type it here yourself."

    private val COMMERCE = Regex(
        """\b(order(?:ing|ed)?|deliver(?:y|ed|ing)?|food|pizza|swiggy|zomato|domino'?s|blinkit|zepto|cab|uber|ola|rapido|ride|taxi|""" +
            """pay(?:ment|ing)?|paid|upi|gpay|phonepe|paytm|buy|bought|purchase|shop(?:ping)?|cart|checkout|book(?:ed|ing)?|ticket|hotel|reservation|table|""" +
            """send money|transfer|recharge)\b""", I)

    /** Requests that need a tool Loki doesn't have; answered straight away, the model never sees them. */
    private val OUT_OF_SCOPE = Regex(
        """^(?:hey\s+|ok\s+|okay\s+)?(?:loki[,\s]+)?(?:please\s+|pls\s+)?(?:can you\s+|could you\s+|will you\s+|i want you to\s+|go\s+|just\s+)?(?:please\s+)?""" +
            """(order|book|buy|purchase|pay|send|transfer|get|call|reserve|recharge)\b(?:\s+(?:me|us|him|her))?\s+""" +
            """(?:an?\s+|some\s+|the\s+|my\s+|\d+\s+)?(?:\w+\s+){0,3}?""" +
            """(pizza|food|burger|biryani|dinner|lunch|breakfast|meal|coffee|groceries|grocery|cab|uber|ola|rapido|taxi|auto|ride|""" +
            """ticket|tickets|flight|train|bus|hotel|room|table|money|rs\.?|₹|rupees|payment|bill|recharge|amazon|flipkart|swiggy|zomato|domino'?s)\b""", I)

    fun claimsAction(text: String) = CLAIMS.any { it.containsMatchIn(text) }

    fun inventsPersonalData(text: String) = INVENTED.any { it.containsMatchIn(text) }

    /** The user asked for something Loki has no tool for (food, rides, payments, shopping). */
    private val MONEY = Regex("""\b(pay|payment|money|rs\.?|₹|rupees|bill|recharge|transfer|send)\b""", I)
    private val RIDE_W = Regex("""\b(cab|uber|ola|rapido|taxi|auto|ride)\b""", I)
    private val FOOD_W = Regex("""\b(pizza|food|burger|biryani|dinner|lunch|breakfast|meal|coffee|swiggy|zomato|domino'?s)\b""", I)

    /**
     * The user asked for something Loki has no tool for. Payments and money are always out.
     * Food / rides / shopping are out unless he switched those apps on ([apps] = kinds that are on).
     */
    fun outOfScope(userText: String, apps: Set<com.loki.agent.apps.AppKind> = emptySet()): Boolean {
        val t = userText.trim()
        val m = OUT_OF_SCOPE.find(t) ?: return false
        val what = m.value
        if (MONEY.containsMatchIn(m.groupValues[1] + " " + m.groupValues[2]) || m.groupValues[1].lowercase() in setOf("pay", "send", "transfer", "recharge")) return true
        if (apps.isEmpty()) return true
        if (Regex("""^(ticket|tickets|flight|train|bus|hotel|room|table|money|bill|recharge|payment)$""", I).matches(m.groupValues[2])) return true
        return when {
            RIDE_W.containsMatchIn(what) -> com.loki.agent.apps.AppKind.RIDE !in apps
            FOOD_W.containsMatchIn(what) -> com.loki.agent.apps.AppKind.FOOD !in apps
            else -> apps.none { it == com.loki.agent.apps.AppKind.SHOP || it == com.loki.agent.apps.AppKind.QUICK }
        }
    }

    /**
     * Checks a model reply that came with no successful tool run.
     * [toolRan] = a tool actually succeeded in this turn. [userText] helps pick the right refusal.
     */
    const val NOT_FINAL = "Correction, boss: I can't order, pay or book anything. At most I fill a cart or pick a ride, " +
        "and the final Pay or Book tap is yours in the app. Nothing has been ordered, paid or booked by me."

    /**
     * [confirmed] = the app itself showed a confirmation after HE tapped (ConfirmWatch saw it).
     * Without that, any "ordered / paid / booked" line is replaced, even after a tool ran.
     */
    fun clean(text: String, toolRan: Boolean, userText: String = "", confirmed: Boolean = false): String {
        if (inventsPersonalData(text)) return NO_PERSONAL
        if (!confirmed && claimsFinal(text)) return NOT_FINAL
        if (toolRan || !claimsAction(text)) return text
        return if (COMMERCE.containsMatchIn(text) || COMMERCE.containsMatchIn(userText)) NO_ORDERS else HONEST
    }
}

/** Adds a not-financial-advice note to money questions. */
object FinanceNote {
    const val NOTE = "Not financial advice. For real decisions, talk to a SEBI-registered adviser."
    private val WORDS = Regex(
        """\b(invest(?:ing|ment|ments)?|stocks?|share (?:market|price)s?|mutual funds?|nifty|sensex|index funds?|etfs?|crypto|bitcoin|ethereum|""" +
            """fixed deposits?|fd|ppf|nps|elss|monthly sip|sip (?:plan|amount|investment)s?|start(?:ing)? (?:a )?sip|loans?|emi|interest rates?|tax(?:es)?|itr|insurance|portfolio|trading|ipo|""" +
            """gold (?:rate|price|etf|bond)s?|sgb|dividends?|credit score|savings? account)\b""", RegexOption.IGNORE_CASE)

    fun applies(question: String, answer: String = ""): Boolean =
        WORDS.findAll(question).count() >= 1 && (answer.isEmpty() || !answer.contains("SEBI-registered"))
}
