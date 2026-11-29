package com.loki.agent.core

/** Spots OTP and bank messages so they don't get forwarded or shared by accident. */
object SensitiveFilter {
    private val otpWords = Regex(
        """\b(otp|one[\s-]?time|verification code|passcode|security code|auth(entication)? code|login code|code is|pin)\b""",
        RegexOption.IGNORE_CASE
    )
    private val bankWords = Regex(
        """\b(debited|credited|a/c|acct|account no|upi|avl bal|available balance|card ending|neft|imps|rtgs|cvv)\b""",
        RegexOption.IGNORE_CASE
    )
    private val code = Regex("""\b\d{4,8}\b""")

    fun isOtp(text: String) = otpWords.containsMatchIn(text) && code.containsMatchIn(text)
    fun isBank(text: String) = bankWords.containsMatchIn(text)
    fun isSensitive(text: String) = isOtp(text) || isBank(text)
}
