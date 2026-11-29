package com.loki.agent.apps

import com.loki.agent.brain.tools.ToolCall
import com.loki.agent.brain.tools.ToolResult

/**
 * Chat tools for shopping, food, rides and maps. They search, compare and fill carts or pick a ride,
 * then hand over with a confirm card. They never pay, place an order or book: that last tap is his,
 * in the real app. Replies only say what really happened on screen.
 */
object AppTools {
    val NAMES = listOf(
        "search_products", "compare_prices", "food_search", "add_to_cart", "open_cart",
        "ride_quote", "book_ride_prepare", "navigate", "find_places", "eta",
    )

    private val NEEDS: Map<String, Set<AppKind>> = mapOf(
        "search_products" to setOf(AppKind.SHOP, AppKind.QUICK), "compare_prices" to setOf(AppKind.SHOP, AppKind.QUICK),
        "food_search" to setOf(AppKind.FOOD), "add_to_cart" to setOf(AppKind.SHOP, AppKind.QUICK, AppKind.FOOD),
        "open_cart" to setOf(AppKind.SHOP, AppKind.QUICK, AppKind.FOOD), "ride_quote" to setOf(AppKind.RIDE),
        "book_ride_prepare" to setOf(AppKind.RIDE), "navigate" to setOf(AppKind.MAPS), "find_places" to setOf(AppKind.MAPS),
        "eta" to setOf(AppKind.MAPS),
    )

    /** Tool lines for the prompt, only for apps he switched on (keeps the offline model's prompt short). */
    fun spec(enabled: Set<AppId>): String {
        val kinds = enabled.map { it.kind }.toSet()
        fun names(vararg k: AppKind) = enabled.filter { it.kind in k }.joinToString("/") { it.name.lowercase() }
        val l = mutableListOf<String>()
        if (AppKind.SHOP in kinds || AppKind.QUICK in kinds) {
            l += "search_products(query, store: ${names(AppKind.SHOP, AppKind.QUICK)})"
            l += "compare_prices(query)  - same item across the shopping apps"
        }
        if (AppKind.FOOD in kinds) l += "food_search(query, app: ${names(AppKind.FOOD)})"
        if (kinds.any { it in setOf(AppKind.SHOP, AppKind.QUICK, AppKind.FOOD) }) {
            l += "add_to_cart(store, item, qty)  - only fills the cart; he pays in the app"
            l += "open_cart(store)"
        }
        if (AppKind.RIDE in kinds) {
            l += "ride_quote(to, app: ${names(AppKind.RIDE)} or all)"
            l += "book_ride_prepare(app, to, type)  - picks the ride; he taps Book himself"
        }
        if (AppKind.MAPS in kinds) { l += "navigate(to, mode: drive/walk/bike/two-wheeler)"; l += "find_places(query)"; l += "eta(to, mode)" }
        return l.joinToString("\n")
    }

    fun run(call: ToolCall, env: AppEnv?): ToolResult {
        if (env == null) return off("Apps aren't set up on this phone.")
        val need = NEEDS[call.name] ?: return off("No such app tool.")
        if (env.enabledOf(need).isEmpty()) return off("None of the apps for that are switched on. Turn them on in CONFIG → Apps.")
        return try {
            when (call.name) {
                "search_products" -> search(call, env)
                "compare_prices" -> compare(call, env)
                "food_search" -> food(call, env)
                "add_to_cart" -> addToCart(call, env)
                "open_cart" -> openCart(call, env)
                "ride_quote" -> rideQuote(call, env)
                "book_ride_prepare" -> rideprepare(call, env)
                "navigate" -> navigate(call, env)
                "find_places" -> findPlaces(call, env)
                "eta" -> eta(call, env)
                else -> off("No such app tool.")
            }
        } catch (e: Exception) {
            ToolResult(false, "FAILED · ${e.javaClass.simpleName}", "That didn't work (${e.javaClass.simpleName}). Nothing was changed in the app.")
        }
    }

    // ---------- helpers ----------

    private fun AppEnv.enabledOf(kinds: Set<AppKind>) = AppId.entries.filter { it.kind in kinds && enabled(it) }

    private fun off(why: String) = ToolResult(false, "OFF · app tools", why)
    private fun bad(what: String) = ToolResult(false, "BAD ARGS · $what", "I didn't catch the $what, so I didn't open anything.")
    private fun needHelper(app: String) = ToolResult(false, "NEEDS ACCESSIBILITY",
        "I need the Loki app helper (accessibility) switched on to read or tap in $app. It's in CONFIG → Apps. Nothing was done.")

    private fun pickApp(arg: String?, kinds: Set<AppKind>, env: AppEnv, fallback: AppId? = null): AppId? {
        val named = AppId.find(arg)
        if (named != null) return named.takeIf { it.kind in kinds }
        return fallback?.takeIf { it.kind in kinds && env.enabled(it) } ?: env.enabledOf(kinds).firstOrNull()
    }

    private fun disabled(app: AppId) = ToolResult(false, "OFF · ${app.name.lowercase()}", "${app.label} is switched off. Turn it on in CONFIG → Apps if you want me to use it.")

    /** Polls the app's screen until [done] says yes or time runs out. Returns the last screen seen. */
    private fun waitScreen(env: AppEnv, app: AppId, timeoutMs: Long, done: (List<String>) -> Boolean): List<String>? {
        val end = env.now() + timeoutMs
        var last: List<String>? = null
        while (true) {
            env.screen(app)?.let { last = it; if (done(it)) return it }
            if (env.now() >= end) return last
            env.sleep(600)
        }
    }

    /** Opens a search in the app (link first, typing as fallback). Returns the screen lines, or null if it couldn't read. */
    private fun openSearch(env: AppEnv, app: AppId, query: String, parse: (List<String>) -> Boolean): Pair<Boolean, List<String>?> {
        val link = DeepLinks.search(app, query, env.amazonTag)
        val opened = link != null && env.open(app, link)
        if (!opened) {
            if (!env.launch(app)) return false to null
            if (!env.automationOn()) return true to null
            waitScreen(env, app, 8_000) { it.isNotEmpty() }
            if (!env.typeSearch(app, query)) return true to null
        }
        if (!env.automationOn()) return true to null
        return true to waitScreen(env, app, 14_000, parse)
    }

    private fun offerLine(app: AppId, o: Offer) =
        "${app.label} · ${o.title.take(48)}" + (o.size?.let { " · $it" } ?: "") + " · ₹${o.price}" + (o.eta?.let { " · ${it}" } ?: "")

    // ---------- shopping ----------

    private fun search(call: ToolCall, env: AppEnv): ToolResult {
        val query = call.args["query"]?.trim()?.takeIf { it.length >= 2 } ?: return bad("product")
        val app = pickApp(call.args["store"] ?: call.args["app"], setOf(AppKind.SHOP, AppKind.QUICK), env) ?: return bad("store")
        if (!env.enabled(app)) return disabled(app)
        val (opened, lines) = openSearch(env, app, query) { ScreenParse.offers(it).isNotEmpty() }
        if (!opened) return ToolResult(false, "FAILED · couldn't open ${app.label}", "Couldn't open ${app.label}. Is it installed?")
        val offers = lines?.let { ScreenParse.offers(it, 6) } ?: emptyList()
        if (offers.isEmpty()) return ToolResult(true, "OPENED · ${app.name.lowercase()} search",
            "${app.label} is open on \"$query\"." + if (lines == null) " Prices aren't readable without the Loki app helper (accessibility), so have a look yourself." else " I couldn't read prices off that screen, so have a look yourself.")
        env.backToLoki()
        val top = offers.take(5)
        return ToolResult(true, "OK · ${offers.size} results", "Top results on ${app.label} for \"$query\", boss. Nothing is in the cart yet; say which one to add.",
            lines = top.map { offerLine(app, it) })
    }

    private fun compare(call: ToolCall, env: AppEnv): ToolResult {
        val query = call.args["query"]?.trim()?.takeIf { it.length >= 2 } ?: return bad("product")
        if (!env.automationOn()) return needHelper("the shopping apps")
        val stores = call.args["stores"]?.split(',', '/', ' ')?.mapNotNull { AppId.find(it) }?.filter { env.enabled(it) && it.kind in setOf(AppKind.SHOP, AppKind.QUICK) }
            ?.takeIf { it.isNotEmpty() } ?: env.enabledOf(setOf(AppKind.SHOP, AppKind.QUICK))
        val found = mutableListOf<Pair<AppId, Offer>>()
        val missed = mutableListOf<String>()
        for (app in stores) {
            val (_, lines) = openSearch(env, app, query) { ScreenParse.offers(it).isNotEmpty() }
            val best = lines?.let { ScreenParse.bestMatch(ScreenParse.offers(it, 10), query) }
            if (best != null) found += app to best else missed += app.label
        }
        env.backToLoki()
        if (found.isEmpty()) return ToolResult(false, "FAILED · no prices read", "I couldn't read a price for \"$query\" in ${stores.joinToString { it.label }}. Nothing was added anywhere.")
        val sorted = found.sortedBy { it.second.price }
        val (app, o) = sorted.first()
        val rest = sorted.drop(1).joinToString(", ") { "${it.first.label} ₹${it.second.price}" }
        return ToolResult(true, "OK · ${found.size} stores", "Cheapest for \"$query\": ${app.label}, ${o.title.take(40)} at ₹${o.price}." +
            (if (rest.isNotEmpty()) " Then $rest." else "") + " Delivery fees and coupons aren't counted, so check the cart." +
            (if (missed.isNotEmpty()) " Couldn't read ${missed.joinToString()}." else ""),
            lines = sorted.map { offerLine(it.first, it.second) })
    }

    private fun food(call: ToolCall, env: AppEnv): ToolResult {
        val query = call.args["query"]?.trim()?.takeIf { it.length >= 2 } ?: return bad("dish")
        val app = pickApp(call.args["app"], setOf(AppKind.FOOD), env, env.foodDefault) ?: return bad("app")
        if (!env.enabled(app)) return disabled(app)
        val (opened, lines) = openSearch(env, app, query) { ScreenParse.offers(it).isNotEmpty() }
        if (!opened) return ToolResult(false, "FAILED · couldn't open ${app.label}", "Couldn't open ${app.label}. Is it installed?")
        val offers = lines?.let { ScreenParse.offers(it, 6) } ?: emptyList()
        if (offers.isEmpty()) return ToolResult(true, "OPENED · ${app.name.lowercase()}", "${app.label} is open on \"$query\"." +
            if (lines == null) " I can't read the menu without the Loki app helper (accessibility)." else " I couldn't read prices off that screen.")
        env.backToLoki()
        return ToolResult(true, "OK · ${offers.size} options", "Here's what ${app.label} shows for \"$query\". Nothing is ordered; tell me which to add to the cart.",
            lines = offers.take(5).map { offerLine(app, it) })
    }

    private fun addToCart(call: ToolCall, env: AppEnv): ToolResult {
        val item = call.args["item"]?.trim()?.takeIf { it.length >= 2 } ?: call.args["query"]?.trim()?.takeIf { it.length >= 2 } ?: return bad("item")
        val app = pickApp(call.args["store"] ?: call.args["app"], setOf(AppKind.SHOP, AppKind.QUICK, AppKind.FOOD), env) ?: return bad("store")
        if (!env.enabled(app)) return disabled(app)
        val qty = call.args["qty"]?.filter { it.isDigit() }?.toIntOrNull()?.coerceIn(1, 5) ?: 1
        if (app == AppId.AMAZON && DeepLinks.isAsin(item)) {
            val link = DeepLinks.amazonAddToCart(item, qty, env.amazonTag)
            if (!env.open(app, link)) return ToolResult(false, "FAILED · couldn't open Amazon", "Couldn't open Amazon.")
            val card = ConfirmCard(app, "Amazon add-to-cart page", listOf("${item.uppercase()} × $qty"), null, "Pay", DeepLinks.amazonCart())
            env.cardShown(card)
            return ToolResult(true, "PREPARED · amazon add page", "Amazon is showing its add-to-cart page for ${item.uppercase()}. Amazon asks you to confirm that step yourself, and paying is yours too.", card = card)
        }
        if (!env.automationOn()) return needHelper(app.label)
        val (opened, lines) = openSearch(env, app, item) { ScreenParse.offers(it).isNotEmpty() }
        if (!opened) return ToolResult(false, "FAILED · couldn't open ${app.label}", "Couldn't open ${app.label}.")
        val offer = lines?.let { ScreenParse.bestMatch(ScreenParse.offers(it, 12), item) }
            ?: return ToolResult(false, "FAILED · not found", "I couldn't find \"$item\" on ${app.label}'s screen, so nothing was added.")
        val before = ScreenParse.cartCount(lines) ?: 0
        val addLabel = if (app == AppId.AMAZON) "Add to cart" else "ADD"
        if (!env.tap(app, TapPurpose.ADD_TO_CART, addLabel, offer.title))
            return ToolResult(false, "FAILED · no ADD button", "I found ${offer.title.take(40)} but couldn't find a safe ADD button for it. Nothing was added.")
        repeat(qty - 1) { env.sleep(500); env.tap(app, TapPurpose.ADD_TO_CART, "+", offer.title) }
        val after = waitScreen(env, app, 5_000) { (ScreenParse.cartCount(it) ?: 0) > before }
        val count = after?.let { ScreenParse.cartCount(it) } ?: 0
        if (count <= before) return ToolResult(false, "UNVERIFIED · cart didn't change",
            "I tapped ADD on ${offer.title.take(40)} but the cart didn't change on screen, so I'm not counting it. Check ${app.label}.")
        val card = ConfirmCard(app, "Cart in ${app.label}", listOf("${offer.title.take(48)} × $qty · ₹${offer.price}"), null, "Pay", DeepLinks.cart(app))
        env.cardShown(card)
        env.backToLoki()
        return ToolResult(true, "OK · in cart ($count)", "Put ${offer.title.take(48)} (₹${offer.price}${if (qty > 1) " × $qty" else ""}) in your ${app.label} cart. " +
            "I don't pay or place orders: open the cart and tap Pay yourself if it looks right.", card = card,
            lines = listOf(offerLine(app, offer)))
    }

    private fun openCart(call: ToolCall, env: AppEnv): ToolResult {
        val app = pickApp(call.args["store"] ?: call.args["app"], setOf(AppKind.SHOP, AppKind.QUICK, AppKind.FOOD), env) ?: return bad("store")
        if (!env.enabled(app)) return disabled(app)
        val link = DeepLinks.cart(app)
        val opened = if (link != null) env.open(app, link) else env.launch(app)
        if (!opened) return ToolResult(false, "FAILED · couldn't open ${app.label}", "Couldn't open ${app.label}.")
        if (link == null && env.automationOn()) {
            waitScreen(env, app, 6_000) { it.isNotEmpty() }
            env.tap(app, TapPurpose.OPEN_CART, "View Cart", null)
        }
        val total = if (env.automationOn()) waitScreen(env, app, 6_000) { ScreenParse.cartTotal(it) != null }?.let { ScreenParse.cartTotal(it) } else null
        val card = ConfirmCard(app, "Cart in ${app.label}", emptyList(), total, "Pay", link)
        env.cardShown(card)
        return ToolResult(true, "OPENED · cart", "Your ${app.label} cart is open" + (total?.let { ", total ₹$it" } ?: "") +
            ". Paying is your tap, not mine.", card = card)
    }

    // ---------- rides ----------

    private fun openRide(env: AppEnv, app: AppId, to: String, place: Place?, type: String?): Boolean {
        val link = place?.let { DeepLinks.ride(app, it, type) }
        if (link != null && env.open(app, link)) return true
        if (!env.launch(app)) return false
        if (!env.automationOn()) return true
        waitScreen(env, app, 8_000) { it.isNotEmpty() }
        if (!env.typeSearch(app, to)) return true
        val sugg = waitScreen(env, app, 6_000) { s -> s.any { it.contains(to.split(' ').first(), ignoreCase = true) } }
        sugg?.firstOrNull { it.contains(to.split(' ').first(), ignoreCase = true) && SafeTap.allowed(TapPurpose.PICK_ROW, it) }
            ?.let { env.tap(app, TapPurpose.PICK_ROW, null, it) }
        return true
    }

    private fun rideLine(app: AppId, r: RideOption) =
        "${app.label} · ${r.name} · ₹${r.price}" + (r.high?.let { "-$it" } ?: "") + (r.eta?.let { " · $it away" } ?: "")

    private fun rideQuote(call: ToolCall, env: AppEnv): ToolResult {
        val to = (call.args["to"] ?: call.args["destination"])?.trim()?.takeIf { it.length >= 2 } ?: return bad("destination")
        val apps = AppId.find(call.args["app"])?.let { a -> if (!env.enabled(a)) return disabled(a); listOf(a) }
            ?: env.enabledOf(setOf(AppKind.RIDE))
        val place = env.geocode(to)
        if (!env.automationOn()) {
            val app = apps.first()
            if (!openRide(env, app, to, place, call.args["type"])) return ToolResult(false, "FAILED · couldn't open ${app.label}", "Couldn't open ${app.label}.")
            return ToolResult(true, "OPENED · ${app.name.lowercase()}", "${app.label} is open with $to as the drop" +
                (if (place == null && app == AppId.UBER) " (I couldn't find it on the map, so check the drop)" else "") +
                ". Fares are on that screen; I can only read them with the Loki app helper on. Nothing is booked.")
        }
        val found = mutableListOf<Pair<AppId, RideOption>>()
        val missed = mutableListOf<String>()
        for (app in apps) {
            if (!openRide(env, app, to, place, call.args["type"])) { missed += app.label; continue }
            val lines = waitScreen(env, app, 18_000) { ScreenParse.rides(it).isNotEmpty() }
            val opts = lines?.let { ScreenParse.rides(it) } ?: emptyList()
            if (opts.isEmpty()) missed += app.label else opts.forEach { found += app to it }
        }
        env.backToLoki()
        if (found.isEmpty()) return ToolResult(false, "FAILED · no fares read", "I couldn't read fares to $to in ${apps.joinToString { it.label }}. Nothing is booked.")
        val sorted = found.sortedBy { it.second.price }
        val (a, r) = sorted.first()
        return ToolResult(true, "OK · ${found.size} options", "Cheapest to $to: ${a.label} ${r.name} at ₹${r.price}" + (r.eta?.let { ", $it away" } ?: "") +
            ". Fares move fast and nothing is booked. Say the word and I'll set one up for you to book." +
            (if (missed.isNotEmpty()) " Couldn't read ${missed.joinToString()}." else ""),
            lines = sorted.take(8).map { rideLine(it.first, it.second) })
    }

    private fun rideprepare(call: ToolCall, env: AppEnv): ToolResult {
        val to = (call.args["to"] ?: call.args["destination"])?.trim()?.takeIf { it.length >= 2 } ?: return bad("destination")
        val app = pickApp(call.args["app"], setOf(AppKind.RIDE), env) ?: return bad("app")
        if (!env.enabled(app)) return disabled(app)
        val type = call.args["type"]?.trim()
        val place = env.geocode(to)
        if (!openRide(env, app, to, place, type)) return ToolResult(false, "FAILED · couldn't open ${app.label}", "Couldn't open ${app.label}.")
        if (!env.automationOn()) {
            val card = ConfirmCard(app, "${app.label} to $to", listOf("Pick the ride type and book it yourself"), null, "Book", null)
            env.cardShown(card)
            return ToolResult(true, "OPENED · ${app.name.lowercase()}", "${app.label} is open with $to as the drop. Pick the ride and tap Book yourself; I don't book.", card = card)
        }
        val lines = waitScreen(env, app, 18_000) { ScreenParse.rides(it).isNotEmpty() }
        val opts = lines?.let { ScreenParse.rides(it) } ?: emptyList()
        if (opts.isEmpty()) return ToolResult(false, "FAILED · no fares read", "${app.label} is open but I couldn't read the ride options. Nothing is booked.")
        val words = type?.lowercase()?.split(Regex("\\W+"))?.filter { it.length >= 2 } ?: emptyList()
        val pick = opts.filter { o -> words.isNotEmpty() && words.all { o.name.lowercase().contains(it) } }.minByOrNull { it.price }
            ?: opts.filter { o -> words.any { o.name.lowercase().contains(it) } }.minByOrNull { it.price }
            ?: opts.minByOrNull { it.price }!!
        val tapped = env.tap(app, TapPurpose.PICK_ROW, null, pick.name)
        val card = ConfirmCard(app, "${app.label} to $to", listOf(rideLine(app, pick), "Pickup: your current location"), pick.price, "Book", null)
        env.cardShown(card)
        env.backToLoki()
        return ToolResult(true, if (tapped) "PREPARED · ${pick.name} selected" else "PREPARED · fares shown",
            "${app.label} is ready" + (if (tapped) " with ${pick.name} selected" else "") + ", ₹${pick.price}, from where you are to $to. " +
                "I haven't booked anything. Open ${app.label} and tap the book button yourself if it looks right.",
            card = card, lines = opts.take(6).map { rideLine(app, it) })
    }

    // ---------- maps ----------

    private fun navigate(call: ToolCall, env: AppEnv): ToolResult {
        val to = (call.args["to"] ?: call.args["destination"])?.trim()?.takeIf { it.length >= 2 } ?: return bad("destination")
        if (!env.enabled(AppId.MAPS)) return disabled(AppId.MAPS)
        val mode = call.args["mode"]
        if (!env.open(AppId.MAPS, DeepLinks.mapsNavigate(to, mode))) return ToolResult(false, "FAILED · couldn't open Maps", "Couldn't open Google Maps.")
        return ToolResult(true, "OK · navigation", "Google Maps is navigating to $to (${modeName(mode)}). Eyes on the road, boss.")
    }

    private fun modeName(m: String?) = when (DeepLinks.mode(m)) { "w" -> "walking"; "b" -> "cycling"; "l" -> "two-wheeler"; else -> "driving" }

    private fun findPlaces(call: ToolCall, env: AppEnv): ToolResult {
        val query = call.args["query"]?.trim()?.takeIf { it.length >= 2 } ?: return bad("place")
        if (!env.enabled(AppId.MAPS)) return disabled(AppId.MAPS)
        val near = call.args["near"]?.trim()?.takeIf { it.isNotEmpty() }
        val full = if (near != null) "$query near $near" else query
        if (!env.open(AppId.MAPS, DeepLinks.mapsSearch(full))) return ToolResult(false, "FAILED · couldn't open Maps", "Couldn't open Google Maps.")
        if (!env.automationOn()) return ToolResult(true, "OPENED · maps search", "Google Maps is showing \"$full\".")
        val places = waitScreen(env, AppId.MAPS, 12_000) { ScreenParse.places(it).isNotEmpty() }?.let { ScreenParse.places(it) } ?: emptyList()
        if (places.isEmpty()) return ToolResult(true, "OPENED · maps search", "Google Maps is showing \"$full\"; I couldn't read the list, so have a look.")
        env.backToLoki()
        return ToolResult(true, "OK · ${places.size} places", "Top spots for \"$full\" on Google Maps:", lines = places)
    }

    private fun eta(call: ToolCall, env: AppEnv): ToolResult {
        val to = (call.args["to"] ?: call.args["destination"])?.trim()?.takeIf { it.length >= 2 } ?: return bad("destination")
        if (!env.enabled(AppId.MAPS)) return disabled(AppId.MAPS)
        val mode = call.args["mode"]
        if (!env.open(AppId.MAPS, DeepLinks.mapsDirections(to, mode))) return ToolResult(false, "FAILED · couldn't open Maps", "Couldn't open Google Maps.")
        if (!env.automationOn()) return ToolResult(true, "OPENED · directions", "Google Maps has the route to $to; the travel time is on screen.")
        val t = waitScreen(env, AppId.MAPS, 12_000) { ScreenParse.travel(it) != null }?.let { ScreenParse.travel(it) }
            ?: return ToolResult(true, "OPENED · directions", "Google Maps has the route to $to; I couldn't read the time, so have a look.")
        env.backToLoki()
        return ToolResult(true, "OK · $t", "About $t to $to (${modeName(mode)}), per Google Maps right now.", detail = "$to · $t")
    }
}
