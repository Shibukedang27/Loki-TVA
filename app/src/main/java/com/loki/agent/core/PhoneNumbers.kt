package com.loki.agent.core

/** Small helpers for comparing phone numbers that come in different formats (+91, 0, spaces). */
object PhoneNumbers {
    fun digits(n: String?): String = n?.filter { it.isDigit() } ?: ""

    /** Same number if the last 10 digits match (handles +91 / 0 prefixes). */
    fun same(a: String?, b: String?): Boolean {
        val x = digits(a)
        val y = digits(b)
        if (x.isEmpty() || y.isEmpty()) return false
        if (x.length >= 10 && y.length >= 10) return x.takeLast(10) == y.takeLast(10)
        return x == y
    }

    /** Sender ids like "VM-HDFCBK" or 5 digit short codes can't take a reply. */
    fun looksLikeMobile(n: String?): Boolean =
        n != null && n.none { it.isLetter() } && digits(n).length >= 10
}
