package com.loki.agent.apps

/** What the app tools may do on the phone. AndroidAppEnv is the real one; tests use a fake. */
interface AppEnv {
    fun enabled(app: AppId): Boolean
    fun installed(app: AppId): Boolean
    /** The accessibility helper is switched on and connected. */
    fun automationOn(): Boolean
    /** Opens [link] in [app] (falls back to the browser for web links). */
    fun open(app: AppId, link: String): Boolean
    fun launch(app: AppId): Boolean
    /** Visible text of [app]'s screen with OTP/card lines removed; null when the app isn't in front. */
    fun screen(app: AppId): List<String>?
    /** Taps the app's search box, types [text] and submits. */
    fun typeSearch(app: AppId, text: String): Boolean
    /** Taps [label] (or the row itself when null) in the row containing [rowText]. Checked by SafeTap. */
    fun tap(app: AppId, purpose: TapPurpose, label: String?, rowText: String?): Boolean
    fun geocode(place: String): Place?
    fun backToLoki()
    fun sleep(ms: Long)
    fun now(): Long
    val amazonTag: String get() = ""
    val foodDefault: AppId get() = AppId.SWIGGY
    /** Called when a confirm card is shown, so the helper can notice when he really pays / books. */
    fun cardShown(card: ConfirmCard) {}
}
