package com.loki.agent.apps

import java.net.URLEncoder
import java.util.Locale

/** Links that open each app on the right screen. Pure strings so they can be unit tested. */
object DeepLinks {
    private fun q(s: String) = URLEncoder.encode(s.trim(), "UTF-8")           // spaces -> +
    private fun q20(s: String) = q(s).replace("+", "%20")                    // for custom schemes
    private fun d(x: Double) = String.format(Locale.US, "%.6f", x)

    fun amazonSearch(query: String, tag: String = "") =
        "https://www.amazon.in/s?k=${q(query)}" + if (tag.isNotBlank()) "&tag=${q(tag)}" else ""

    /** Amazon's official Add-to-Cart form. Amazon shows a page where he confirms adding; nothing is bought. */
    fun amazonAddToCart(asin: String, qty: Int = 1, tag: String = ""): String {
        require(isAsin(asin)) { "not an ASIN" }
        return "https://www.amazon.in/gp/aws/cart/add.html?ASIN.1=${asin.uppercase()}&Quantity.1=${qty.coerceIn(1, 10)}" +
            if (tag.isNotBlank()) "&AssociateTag=${q(tag)}" else ""
    }

    fun amazonCart() = "https://www.amazon.in/gp/cart/view.html"
    fun isAsin(s: String) = Regex("^[A-Z0-9]{10}$").matches(s.trim().uppercase()) && s.trim().uppercase().startsWith("B0")

    fun blinkitSearch(query: String) = "https://blinkit.com/s/?q=${q20(query)}"
    fun zeptoSearch(query: String) = "https://www.zeptonow.com/search?query=${q(query)}"
    fun instamartSearch(query: String) = "swiggy://stores/instamart/search?query=${q20(query)}"
    fun swiggyFoodSearch(query: String) = "https://www.swiggy.com/search?query=${q(query)}"

    /** Search link for an app, or null when the app has no usable one (then Loki types the search). */
    fun search(app: AppId, query: String, tag: String = ""): String? = when (app) {
        AppId.AMAZON -> amazonSearch(query, tag)
        AppId.BLINKIT -> blinkitSearch(query)
        AppId.ZEPTO -> zeptoSearch(query)
        AppId.INSTAMART -> instamartSearch(query)
        AppId.SWIGGY -> swiggyFoodSearch(query)
        AppId.MAPS -> mapsSearch(query)
        AppId.ZOMATO, AppId.RAPIDO, AppId.OLA, AppId.UBER -> null
    }

    fun cart(app: AppId): String? = when (app) { AppId.AMAZON -> amazonCart(); else -> null }

    // ---- Google Maps (official intents / Maps URLs) ----
    fun mode(m: String?): String = when (m?.lowercase()?.trim()) {
        "walk", "walking", "w" -> "w"; "bike", "bicycle", "cycling", "b" -> "b"
        "two-wheeler", "two wheeler", "scooter", "motorbike", "l" -> "l"; else -> "d"
    }
    private fun travelMode(m: String?) = when (m?.lowercase()?.trim()) {
        "walk", "walking" -> "walking"; "bike", "bicycle", "cycling" -> "bicycling"
        "two-wheeler", "two wheeler", "scooter", "motorbike" -> "two-wheeler"; "transit", "bus", "metro", "train" -> "transit"
        else -> "driving"
    }
    fun mapsNavigate(dest: String, mode: String? = null) = "google.navigation:q=${q(dest)}&mode=${mode(mode)}"
    fun mapsSearch(query: String) = "geo:0,0?q=${q(query)}"
    fun mapsDirections(dest: String, mode: String? = null, origin: String? = null) =
        "https://www.google.com/maps/dir/?api=1" + (if (!origin.isNullOrBlank()) "&origin=${q(origin)}" else "") +
            "&destination=${q(dest)}&travelmode=${travelMode(mode)}"

    // ---- rides ----
    /** Uber's universal link: pickup = current location, drop set; opens the app on the product list. */
    fun uber(drop: Place) = "https://m.uber.com/ul/?action=setPickup&pickup=my_location" +
        "&dropoff[latitude]=${d(drop.lat)}&dropoff[longitude]=${d(drop.lng)}" +
        "&dropoff[nickname]=${q20(drop.name)}" + if (drop.address.isNotBlank()) "&dropoff[formatted_address]=${q20(drop.address)}" else ""

    val OLA_CATEGORY = mapOf("mini" to "compact", "sedan" to "economy_sedan", "prime" to "luxury_sedan", "auto" to "auto",
        "bike" to "bike", "suv" to "economy_suv", "micro" to "micro")

    /** Ola's app link. Officially it wants a partner token, so it may open on the home screen. */
    fun ola(drop: Place, type: String? = null): String {
        val cat = type?.lowercase()?.let { t -> OLA_CATEGORY.entries.firstOrNull { t.contains(it.key) }?.value }
        return "olacabs://app/launch?drop_lat=${d(drop.lat)}&drop_lng=${d(drop.lng)}&drop_address=${q20(drop.name)}" +
            (if (cat != null) "&category=$cat" else "") + "&landing_page=bk&utm_source=loki"
    }

    fun ride(app: AppId, drop: Place, type: String? = null): String? = when (app) {
        AppId.UBER -> uber(drop); AppId.OLA -> ola(drop, type); else -> null
    }
}
