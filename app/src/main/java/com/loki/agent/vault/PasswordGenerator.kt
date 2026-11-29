package com.loki.agent.vault

import java.security.SecureRandom

object PasswordGenerator {
    private const val UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ"
    private const val LOWER = "abcdefghijkmnopqrstuvwxyz"
    private const val DIGITS = "23456789"
    private const val SYMBOLS = "!@#$%^&*-_=+?"

    fun generate(
        length: Int = 20,
        upper: Boolean = true,
        lower: Boolean = true,
        digits: Boolean = true,
        symbols: Boolean = true,
        random: SecureRandom = SecureRandom(),
    ): String {
        val sets = listOfNotNull(
            UPPER.takeIf { upper }, LOWER.takeIf { lower }, DIGITS.takeIf { digits }, SYMBOLS.takeIf { symbols }
        )
        require(sets.isNotEmpty()) { "Pick at least one character type" }
        require(length in sets.size..128) { "Length must be between ${sets.size} and 128" }
        val all = sets.joinToString("")
        // one from each chosen set so every type is present, then fill and shuffle
        val chars = sets.map { it[random.nextInt(it.length)] }.toMutableList()
        while (chars.size < length) chars += all[random.nextInt(all.length)]
        for (i in chars.indices.reversed()) {
            val j = random.nextInt(i + 1)
            val t = chars[i]; chars[i] = chars[j]; chars[j] = t
        }
        return chars.joinToString("")
    }
}
