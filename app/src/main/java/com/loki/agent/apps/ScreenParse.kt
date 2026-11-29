package com.loki.agent.apps

data class Offer(val title: String, val price: Int, val mrp: Int? = null, val size: String? = null, val eta: String? = null)
data class RideOption(val name: String, val price: Int, val high: Int? = null, val eta: String? = null)

/**
 * Turns the text an app shows on screen (read through accessibility, top to bottom) into prices,
 * ride fares and travel times. Works on plain text so it doesn't depend on any app's layout ids.
 */
object ScreenParse {
    private val I = RegexOption.IGNORE_CASE
    private val PRICE = Regex("""(?:₹|Rs\.?|INR)\s?([0-9][0-9,]*)(?:\.\d{1,2})?""", I)
    private val RANGE = Regex("""(?:₹|Rs\.?)\s?([0-9][0-9,]*)\s*[-–]\s*(?:₹|Rs\.?)?\s?([0-9][0-9,]*)""", I)
    private val ETA = Regex("""\b(\d{1,3})\s*(?:[-–]|to)\s*(\d{1,3})\s*mins?\b|\b(\d{1,3})\s*mins?\b""", I)
    private val SIZE = Regex("""^\s*(?:\d+\s*x\s*)?\d+(?:\.\d+)?\s*(?:g|gm|kg|ml|l|ltr|litre|liter|pc|pcs|piece|pieces|pack|units?|serves\s*\d+)\b.*$""", I)
    private val NOISE = Regex(
        """^(add|\+|-|−|\d+\s*%\s*off.*|.*\boff\b.*|sponsored|ad|bestseller|best seller|new|view cart|cart|search.*|filters?|sort.*|veg|non-veg|""" +
            """customi[sz]able|notify me|out of stock|\d+|\d\.\d.*|free delivery.*|.*\bmins?\b.*|recommended|top picks|more|see all|options?|""" +
            """only \d+ left.*|limited.*|deal.*|save .*|you save.*|mrp.*|inclusive.*|delivery.*|.*\bkm\b.*)$""", I)
    private val SENSITIVE = Regex(
        """\b(otp|one[- ]time password|cvv|upi pin|card number|expiry|valid thru|mpin|pin code to pay)\b|\b(?:\d[ -]?){13,19}\b""", I)

    fun price(s: String): Int? = PRICE.find(s)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()

    /** Lines with OTPs, card numbers and the like are dropped before anything else sees the screen. */
    fun safeLines(lines: List<String>): List<String> =
        lines.map { it.replace('\n', ' ').trim() }.filter { it.isNotEmpty() && !SENSITIVE.containsMatchIn(it) }

    private fun isPriceLine(s: String) = PRICE.containsMatchIn(s) && s.replace(PRICE, "").trim().length <= 6
    private fun titleLike(s: String) = s.length in 3..140 && s.count { it.isLetter() } >= 3 &&
        !NOISE.matches(s.trim()) && !SIZE.matches(s) && !PRICE.containsMatchIn(s)

    fun eta(s: String): String? = ETA.find(s)?.let { m ->
        if (m.groupValues[1].isNotEmpty()) "${m.groupValues[1]}-${m.groupValues[2]} min" else "${m.groupValues[3]} min"
    }

    /** Products or dishes with their price. Deduped by title, in screen order. */
    fun offers(raw: List<String>, max: Int = 8): List<Offer> {
        val lines = safeLines(raw)
        val out = LinkedHashMap<String, Offer>()
        var i = 0
        while (i < lines.size && out.size < max) {
            val line = lines[i]
            val p = price(line)
            if (p != null && p > 0) {
                var title: String? = null; var size: String? = null; var eta: String? = null
                if (!isPriceLine(line)) {
                    // "Amul Taaza Toned Milk 500 ml ₹27" in one line
                    val before = line.substring(0, PRICE.find(line)!!.range.first).trim().trimEnd(',', '|', '·', '-')
                    if (titleLike(before) || before.length >= 6) title = before
                }
                var j = i - 1
                while (title == null && j >= 0 && j >= i - 5) {
                    val l = lines[j]
                    if (isPriceLine(l)) break
                    when {
                        SIZE.matches(l) && size == null -> size = l
                        eta(l) != null && eta == null -> eta = eta(l)
                        titleLike(l) -> title = l
                    }
                    j--
                }
                val next = lines.getOrNull(i + 1)?.let { if (isPriceLine(it)) price(it) else null }
                val mrp = next?.takeIf { it > p }
                if (title != null && title !in out) out[title] = Offer(title, p, mrp, size, eta ?: lines.getOrNull(i + 1)?.let { eta(it) })
                if (mrp != null) i++
            }
            i++
        }
        return out.values.toList()
    }

    /** Best match for [query]: most query words in the title, then cheapest. */
    fun bestMatch(offers: List<Offer>, query: String): Offer? {
        val words = query.lowercase().split(Regex("\\W+")).filter { it.length >= 2 }
        if (words.isEmpty()) return offers.minByOrNull { it.price }
        fun score(o: Offer) = words.count { o.title.lowercase().contains(it) }
        val best = offers.maxOfOrNull { score(it) } ?: return null
        if (best * 2 < words.size) return null
        return offers.filter { score(it) == best }.minByOrNull { it.price }
    }

    private val RIDE_NAMES = Regex(
        """^(uber\s*\w+|go\s*sedan|premier|uberxl|xl|moto|auto|bike(?:\s*lite)?|bike\s*taxi|mini|micro|prime(?:\s*\w+)?|sedan|suv|""" +
            """cab\s*(?:economy|premium|non\s*ac)?|e-?rickshaw|share|intercity|rentals?|comfort|green|uber\s*go)$""", I)

    /** Ride options (name, fare, how far away) from Uber / Ola / Rapido screens. */
    fun rides(raw: List<String>): List<RideOption> {
        val lines = safeLines(raw)
        val out = LinkedHashMap<String, RideOption>()
        for ((i, line) in lines.withIndex()) {
            val p = price(line) ?: continue
            val high = RANGE.find(line)?.groupValues?.get(2)?.replace(",", "")?.toIntOrNull()
            var name: String? = null; var eta: String? = null
            val inline = line.substring(0, PRICE.find(line)!!.range.first).trim().trimEnd(',', '·', '-')
            if (inline.isNotEmpty() && RIDE_NAMES.matches(inline.split(",", "·").first().trim())) name = inline.split(",", "·").first().trim()
            for (j in (i - 1) downTo maxOf(0, i - 4)) {
                val l = lines[j]
                if (price(l) != null) break
                if (eta == null) eta(l)?.let { eta = it }
                if (name == null && (RIDE_NAMES.matches(l) || (l.length <= 22 && l.count { it.isLetter() } >= 3 && eta(l) == null && !NOISE.matches(l)))) name = l
            }
            if (eta == null) lines.getOrNull(i + 1)?.let { eta(it) }?.let { eta = it }
            if (name != null && name !in out) out[name] = RideOption(name, p, high?.takeIf { it > p }, eta)
        }
        return out.values.toList()
    }

    private val DURATION = Regex("""^\s*(?:(\d+)\s*(?:hr|hrs|h|hour|hours))?\s*(?:(\d+)\s*(?:min|mins|minutes))?\s*$""", I)
    private val KM = Regex("""\(?\s*(\d+(?:\.\d+)?)\s*km\s*\)?""", I)

    /** "25 min · 8.2 km" from a Google Maps directions screen. */
    fun travel(raw: List<String>): String? {
        val lines = safeLines(raw)
        val dur = lines.firstOrNull { val m = DURATION.matchEntire(it); m != null && (m.groupValues[1].isNotEmpty() || m.groupValues[2].isNotEmpty()) }
            ?: return null
        val km = lines.firstNotNullOfOrNull { KM.find(it)?.groupValues?.get(1) }
        return dur.trim() + (km?.let { " · $it km" } ?: "")
    }

    /** Places from a Maps search: name followed by a rating like 4.3. */
    fun places(raw: List<String>, max: Int = 5): List<String> {
        val lines = safeLines(raw)
        val rating = Regex("""^([1-5]\.\d)(?:\s*\(?[\d,.]+[kK]?\)?)?$""")
        val out = mutableListOf<String>()
        for (i in 1 until lines.size) {
            val m = rating.matchEntire(lines[i]) ?: continue
            val name = lines[i - 1]
            if (name.count { it.isLetter() } >= 3 && !rating.matches(name) && out.none { it.startsWith(name) }) out += "$name · ${m.groupValues[1]}★"
            if (out.size >= max) break
        }
        return out
    }

    // strongest wording first: "To Pay" beats "Item total"
    private val TOTALS = listOf(
        Regex("""\b(to pay|grand total|total payable|amount payable|order total|bill total)\b""", I),
        Regex("""\b(cart total|total)\b""", I),
        Regex("""\b(subtotal|item total)\b""", I),
    )

    fun cartTotal(raw: List<String>): Int? {
        val lines = safeLines(raw)
        for (t in TOTALS) for ((i, l) in lines.withIndex()) if (t.containsMatchIn(l)) {
            price(l)?.let { return it }
            lines.getOrNull(i + 1)?.let { price(it) }?.let { return it }
        }
        return null
    }

    /** Signs the cart has something in it ("View Cart", "2 items"). Used to check an ADD really worked. */
    fun cartCount(raw: List<String>): Int? {
        val lines = safeLines(raw)
        lines.firstNotNullOfOrNull { Regex("""\b(\d{1,2})\s*items?\b""", I).find(it)?.groupValues?.get(1)?.toIntOrNull() }?.let { return it }
        return if (lines.any { Regex("""\b(view cart|go to cart|item added|added to cart)\b""", I).containsMatchIn(it) }) 1 else null
    }

    private val PLACED = Regex(
        """\b(order placed|order confirmed|order is confirmed|payment successful|payment received|thank you for your order|""" +
            """looking for (?:a )?(?:captain|driver|ride)|finding (?:a |your )?(?:captain|driver|ride)|driver (?:is )?assigned|captain (?:is )?assigned|""" +
            """your ride is confirmed|ride confirmed|meet your driver|preparing your order)\b""", I)

    /** The app itself says an order / ride went through (he tapped Pay / Book). */
    fun confirmed(raw: List<String>): String? = safeLines(raw).firstOrNull { PLACED.containsMatchIn(it) }
}
