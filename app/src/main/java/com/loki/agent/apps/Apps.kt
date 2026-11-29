package com.loki.agent.apps

enum class AppKind { SHOP, FOOD, QUICK, MAPS, RIDE }

/** Apps Loki can drive. Instamart lives inside the Swiggy app, so it shares the package. */
enum class AppId(val label: String, val pkg: String, val kind: AppKind) {
    AMAZON("Amazon", "in.amazon.mShop.android.shopping", AppKind.SHOP),
    SWIGGY("Swiggy", "in.swiggy.android", AppKind.FOOD),
    ZOMATO("Zomato", "com.application.zomato", AppKind.FOOD),
    BLINKIT("Blinkit", "com.grofers.customerapp", AppKind.QUICK),
    INSTAMART("Instamart", "in.swiggy.android", AppKind.QUICK),
    ZEPTO("Zepto", "com.zeptoconsumerapp", AppKind.QUICK),
    MAPS("Google Maps", "com.google.android.apps.maps", AppKind.MAPS),
    RAPIDO("Rapido", "com.rapido.passenger", AppKind.RIDE),
    OLA("Ola", "com.olacabs.customer", AppKind.RIDE),
    UBER("Uber", "com.ubercab", AppKind.RIDE);

    companion object {
        fun find(name: String?): AppId? {
            val n = name?.trim()?.lowercase()?.replace(" ", "")?.replace("swiggyinstamart", "instamart") ?: return null
            if (n.isEmpty()) return null
            return entries.firstOrNull { it.name.lowercase() == n || it.label.lowercase().replace(" ", "") == n }
                ?: when (n) { "googlemaps", "gmaps", "map" -> MAPS; "amazon.in" -> AMAZON; else -> null }
        }
        val PACKAGES: Set<String> get() = entries.map { it.pkg }.toSet()
    }
}

/** How each app is driven, shown in Settings and the README. */
fun AppId.method(): String = when (this) {
    AppId.AMAZON -> "search link + add-to-cart page; reading prices needs accessibility"
    AppId.BLINKIT, AppId.ZEPTO, AppId.INSTAMART -> "search link; prices and ADD need accessibility"
    AppId.SWIGGY -> "search link or typing; prices and ADD need accessibility"
    AppId.ZOMATO -> "no public links: opens the app and types the search (accessibility)"
    AppId.MAPS -> "official Maps links: navigation, search, directions"
    AppId.UBER -> "official Uber link with the drop set; fares need accessibility"
    AppId.OLA -> "Ola app link (best effort); fares need accessibility"
    AppId.RAPIDO -> "no public links: opens the app and types the drop (accessibility)"
}

data class Place(val lat: Double, val lng: Double, val name: String, val address: String = "")

/** What a prepared cart or ride looks like. The last tap (Pay / Book) is always his, in the real app. */
data class ConfirmCard(
    val app: AppId,
    val title: String,
    val lines: List<String>,
    val total: Int?,
    val action: String,      // "Pay" or "Book"
    val link: String?,       // opens the app at the cart / ride screen; null = just launch the app
)
