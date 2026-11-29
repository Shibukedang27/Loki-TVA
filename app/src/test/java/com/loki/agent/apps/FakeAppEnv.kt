package com.loki.agent.apps

/** Scripted phone: screens per app, records every link, launch, type and tap. */
class FakeAppEnv(
    var on: Set<AppId> = AppId.entries.toSet(),
    var helper: Boolean = true,
) : AppEnv {
    val screens = mutableMapOf<AppId, List<String>>()
    /** what a tap changes: (app, purpose, label, row) -> new screen or null to leave it */
    var onTap: (AppId, TapPurpose, String?, String?) -> List<String>? = { _, _, _, _ -> null }
    val opened = mutableListOf<Pair<AppId, String>>()
    val launched = mutableListOf<AppId>()
    val typed = mutableListOf<Pair<AppId, String>>()
    val taps = mutableListOf<String>()
    val cards = mutableListOf<ConfirmCard>()
    var places = mapOf("college" to Place(12.97, 77.59, "College"), "airport" to Place(13.19, 77.70, "Airport"))
    var clock = 0L
    var openWorks = true

    override fun enabled(app: AppId) = app in on
    override fun installed(app: AppId) = true
    override fun automationOn() = helper
    override fun open(app: AppId, link: String): Boolean { opened += app to link; return openWorks }
    override fun launch(app: AppId): Boolean { launched += app; return true }
    override fun screen(app: AppId): List<String>? = if (helper) screens[app] else null
    override fun typeSearch(app: AppId, text: String): Boolean { typed += app to text; return true }
    override fun tap(app: AppId, purpose: TapPurpose, label: String?, rowText: String?): Boolean {
        // same check the real service does
        val text = label ?: rowText ?: return false
        if (!SafeTap.allowed(purpose, text)) { taps += "BLOCKED $text"; return false }
        taps += "${app.name}:$purpose:$text"
        onTap(app, purpose, label, rowText)?.let { screens[app] = it }
        return true
    }
    override fun geocode(place: String): Place? = places[place.lowercase()]
    override fun backToLoki() {}
    override fun sleep(ms: Long) { clock += ms }
    override fun now() = clock
    override fun cardShown(card: ConfirmCard) { cards += card }
}
