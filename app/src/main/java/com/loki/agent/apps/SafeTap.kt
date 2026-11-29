package com.loki.agent.apps

/**
 * The one place that decides what Loki may tap inside another app. Anything that could pay, place
 * an order or confirm a ride is refused here, whatever the model asks for, and there is no setting
 * to turn this off. The accessibility service checks the real button text again before clicking.
 */
enum class TapPurpose { SEARCH_BOX, ADD_TO_CART, OPEN_CART, PICK_ROW }

object SafeTap {
    private val I = RegexOption.IGNORE_CASE
    val FORBIDDEN = Regex(
        """\b(pay|payment|paying|place\s*(?:the\s*)?order|order\s*now|checkout|check\s*out|proceed|confirm\w*|book\w*|request\w*|""" +
            """slide|swipe|buy\s*now|continue|upi|card|cod|cash|wallet|tip|donate|subscribe|membership|otp|log\s*in|login|""" +
            """sign\s*(?:in|up)|delete|remove|cancel\w*|schedule|apply|redeem|claim|send|transfer|recharge|ride\s*now|go\s*now|start\s*trip)\b""", I)

    private val ADD = Regex("""^\s*(\+|add|add\s*\+|add to cart|add to basket|add item|add\s*1)\s*$""", I)
    private val CART = Regex("""\b(view\s*cart|go\s*to\s*cart|cart|basket)\b""", I)
    private val SEARCH = Regex("""\b(search|where\s*to|where\s*are\s*you\s*going|enter\s*destination|drop\s*location|destination)\b""", I)

    fun allowed(purpose: TapPurpose, label: String): Boolean {
        val t = label.trim()
        if (t.isEmpty() || t.length > 160 || FORBIDDEN.containsMatchIn(t)) return false
        return when (purpose) {
            TapPurpose.ADD_TO_CART -> ADD.matches(t)
            TapPurpose.OPEN_CART -> CART.containsMatchIn(t)
            TapPurpose.SEARCH_BOX -> SEARCH.containsMatchIn(t)
            TapPurpose.PICK_ROW -> t.any { it.isLetter() }
        }
    }
}
