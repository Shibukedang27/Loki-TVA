package com.loki.agent.data

import android.content.Context
import com.loki.agent.brain.ProviderChain
import com.loki.agent.brain.ProviderConfig
import com.loki.agent.brain.ProviderId
import com.loki.agent.images.ImageApi
import com.loki.agent.images.ImageProviderConfig
import com.loki.agent.images.ImageProviderId
import com.loki.agent.core.EngineConfig
import java.time.LocalTime

/** All user settings. Secrets (keys, owner number) go through SecureStore. */
class Settings(context: Context) {
    private val p = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secure = SecureStore(context)
    private val app = context.applicationContext ?: context

    var ownerNumber: String
        get() = secure.get("owner_number")
        set(v) = secure.put("owner_number", v.trim())
    /** The owner's name, from their Boss profile (blank on a fresh install). */
    var ownerName: String
        get() = com.loki.agent.profile.Profiles.load(app).name
        set(v) { val pr = com.loki.agent.profile.Profiles.load(app); com.loki.agent.profile.Profiles.save(app, pr.copy(name = v.trim()), seen = false) }

    var briefEnabled by bool("brief_enabled", true)
    var briefTime: String
        get() = p.getString("brief_time", "07:00") ?: "07:00"
        set(v) = p.edit().putString("brief_time", v.trim()).apply()
    var leadMinutes by int("lead_minutes", 10)
    var repeats by int("repeats", 2)
    var gapMinutes by int("gap_minutes", 5)
    var ringSeconds by int("ring_seconds", 30)
    var callOnAlert by bool("call_on_alert", true)

    var forwardOtherSms by bool("forward_sms", true)
    var forwardSensitive by bool("forward_sensitive", false)
    var rejectOwnerCalls by bool("reject_owner_calls", true)
    var rejectOtherCalls by bool("reject_other_calls", false)
    var smsOtherCallers by bool("sms_other_callers", true)
    var brainForOwnerSms by bool("brain_owner_sms", false)

    // ---- chat models ----
    /** Old builds called the custom endpoint "Mac URL", keep reading that key. */
    var customUrl: String
        get() = p.getString("custom_url", null) ?: p.getString("mac_url", "") ?: ""
        set(v) = p.edit().putString("custom_url", v.trim()).apply()
    var customKey: String
        get() = secure.get("custom_key")
        set(v) = secure.put("custom_key", v.trim())
    var groqKey: String
        get() = secure.get("groq_key")
        set(v) = secure.put("groq_key", v.trim())
    var geminiKey: String
        get() = secure.get("gemini_key")
        set(v) = secure.put("gemini_key", v.trim())
    var nvidiaKey: String
        get() = secure.get("nvidia_key")
        set(v) = secure.put("nvidia_key", v.trim())

    fun key(id: ProviderId): String = when (id) {
        ProviderId.GROQ -> groqKey
        ProviderId.GEMINI -> geminiKey
        ProviderId.NVIDIA -> nvidiaKey
        ProviderId.CUSTOM -> customKey
        ProviderId.LOCAL -> ""
    }

    fun setKey(id: ProviderId, v: String) = when (id) {
        ProviderId.GROQ -> groqKey = v
        ProviderId.GEMINI -> geminiKey = v
        ProviderId.NVIDIA -> nvidiaKey = v
        ProviderId.CUSTOM -> customKey = v
        ProviderId.LOCAL -> Unit
    }

    fun model(id: ProviderId): String {
        val old = when (id) { ProviderId.CUSTOM -> "mac_model"; else -> "" }
        return p.getString("model_${id.name.lowercase()}", null)?.takeIf { it.isNotBlank() }
            ?: (if (old.isNotEmpty()) p.getString(old, null) else null)?.takeIf { it.isNotBlank() }
            ?: (if (id == ProviderId.GROQ) p.getString("groq_model", null) else null)?.takeIf { it.isNotBlank() }
            ?: (if (id == ProviderId.NVIDIA) p.getString("nvidia_model", null) else null)?.takeIf { it.isNotBlank() }
            ?: id.defaultModel
    }

    fun setModel(id: ProviderId, v: String) = p.edit().putString("model_${id.name.lowercase()}", v.trim()).apply()

    /** Fallback order, saved as "LOCAL,GROQ,GEMINI,NVIDIA,CUSTOM". */
    var providerOrder: List<ProviderId>
        get() = ProviderChain.parseOrder(p.getString("provider_order", null))
        set(v) = p.edit().putString("provider_order", v.joinToString(",") { it.name }).apply()

    /** "" = go down the chain, otherwise the provider the chat screen uses only. */
    var chatProvider: String
        get() = p.getString("chat_provider", "") ?: ""
        set(v) = p.edit().putString("chat_provider", v).apply()

    fun providerConfigs(): List<ProviderConfig> = providerOrder.map { id ->
        ProviderConfig(
            id = id,
            baseUrl = if (id == ProviderId.CUSTOM) customUrl else id.baseUrl,
            apiKey = key(id),
            model = model(id),
        )
    }

    // ---- on-device model ----
    var localModelPath: String
        get() = p.getString("local_model_path", "") ?: ""
        set(v) = p.edit().putString("local_model_path", v).apply()
    var localContext by int("local_ctx", 2048)
    var localThreads by int("local_threads", 4)
    var localIdleMinutes by int("local_idle_min", 5)
    var downloadWifiOnly by bool("download_wifi_only", true)

    // ---- images ----
    var imageOrder: List<ImageProviderId>
        get() = ImageApi.parseOrder(p.getString("image_order", null))
        set(v) = p.edit().putString("image_order", v.joinToString(",") { it.name }).apply()
    var geminiImageModel: String
        get() = p.getString("gemini_image_model", "")?.ifBlank { null } ?: ImageProviderId.GEMINI.defaultModel
        set(v) = p.edit().putString("gemini_image_model", v.trim()).apply()
    var nvidiaImageModel: String
        get() = p.getString("nvidia_image_model", "")?.ifBlank { null } ?: ImageProviderId.NVIDIA.defaultModel
        set(v) = p.edit().putString("nvidia_image_model", v.trim()).apply()
    var customImageUrl: String
        get() = p.getString("custom_image_url", "") ?: ""
        set(v) = p.edit().putString("custom_image_url", v.trim()).apply()
    var customImageKey: String
        get() = secure.get("custom_image_key")
        set(v) = secure.put("custom_image_key", v.trim())
    var customImageModel: String
        get() = p.getString("custom_image_model", "")?.ifBlank { null } ?: ImageProviderId.CUSTOM.defaultModel
        set(v) = p.edit().putString("custom_image_model", v.trim()).apply()

    fun imageConfigs(): List<ImageProviderConfig> = imageOrder.map { id ->
        when (id) {
            ImageProviderId.GEMINI -> ImageProviderConfig(id, id.baseUrl, geminiKey, geminiImageModel)
            ImageProviderId.NVIDIA -> ImageProviderConfig(id, id.baseUrl, nvidiaKey, nvidiaImageModel)
            ImageProviderId.CUSTOM -> ImageProviderConfig(id, customImageUrl, customImageKey, customImageModel)
        }
    }

    // ---- pins ----
    var amazonTag: String
        get() = p.getString("amazon_tag", "") ?: ""
        set(v) = p.edit().putString("amazon_tag", v.trim()).apply()
    var disclosure: String
        get() = p.getString("disclosure", null) ?: "As an Amazon Associate I earn from qualifying purchases."
        set(v) = p.edit().putString("disclosure", v.trim()).apply()
    var pinBoard: String
        get() = p.getString("pin_board", "") ?: ""
        set(v) = p.edit().putString("pin_board", v.trim()).apply()
    var pinBrand: String
        get() = p.getString("pin_brand", "") ?: ""
        set(v) = p.edit().putString("pin_brand", v.trim()).apply()
    var pinsPerDay by int("pins_per_day", 2)
    var pinsEnabled by bool("pins_enabled", false)
    var pinsPaused by bool("pins_paused", false)
    var pinAutoApprove by bool("pin_auto_approve", false)
    var pinImageMode: String
        get() = p.getString("pin_image_mode", "PHOTO") ?: "PHOTO"
        set(v) = p.edit().putString("pin_image_mode", v).apply()
    var pinStyle: String
        get() = p.getString("pin_style", "clean") ?: "clean"
        set(v) = p.edit().putString("pin_style", v).apply()
    var pinWriteWithModel by bool("pin_write_with_model", true)

    // ---- job alerts from notifications ----
    var watchNotifications by bool("watch_notifs", true)
    var smsEveryJobNotif by bool("sms_every_job_notif", false)
    var extraKeywords: String
        get() = p.getString("extra_keywords", "") ?: ""
        set(v) = p.edit().putString("extra_keywords", v.trim()).apply()
    var eveningSummary by bool("evening_summary", true)
    var summaryTime: String
        get() = p.getString("summary_time", "20:00") ?: "20:00"
        set(v) = p.edit().putString("summary_time", v.trim()).apply()

    var vaultAutoLockSeconds by int("vault_autolock", 120)

    // ---- personality and chat tools ----
    var smsSarcastic by bool("sms_sarcastic", false)   // fixed SMS lines and SMS model replies get drier
    /** "ask" (Ask for everything, default) or "bypass" (Bypass permissions: sends messages without asking). */
    var chatMode: String
        get() = p.getString("chat_mode", "ask") ?: "ask"
        set(v) = p.edit().putString("chat_mode", if (v == "bypass") "bypass" else "ask").apply()
    val bypass: Boolean get() = chatMode == "bypass"
    var chatTools by bool("chat_tools", true)          // chat may set reminders, plan pins and so on
    var chatHaptics by bool("haptics", true)

    // ---- Glyph lights (Nothing phones only, does nothing elsewhere) ----
    var glyphEnabled by bool("glyph_enabled", false)
    var glyphProgress by bool("glyph_progress", true)    // model download / image progress
    var glyphJobFlash by bool("glyph_job_flash", true)   // flash for interview/offer alerts
    var glyphCountdown by bool("glyph_countdown", true)  // last minutes before a reminder
    var glyphPulse by bool("glyph_pulse", true)          // while posting a pin or thinking
    var glyphCountdownMinutes by int("glyph_countdown_min", 5)

    // ---- apps (1.4): each one off until he switches it on ----
    fun appOn(app: com.loki.agent.apps.AppId) = p.getBoolean("app_${app.name.lowercase()}", false)
    fun setAppOn(app: com.loki.agent.apps.AppId, on: Boolean) = p.edit().putBoolean("app_${app.name.lowercase()}", on).apply()
    var foodDefault: String
        get() = p.getString("food_default", "SWIGGY") ?: "SWIGGY"
        set(v) = p.edit().putString("food_default", v).apply()

    // ---- bots ----
    var botsEnabled by bool("bots_enabled", true)          // scheduled bots run on the alarm tick
    var botNotify by bool("bot_notify", true)              // notification when a scheduled bot finishes

    // ---- hands-free voice (1.5) ----
    var voiceOn by bool("voice_on", false)
    var voiceOnlyCharging by bool("voice_only_charging", false)
    var voiceMinBattery by int("voice_min_battery", 20)
    var voiceSpeak by bool("voice_speak", true)          // spoken replies
    var voiceVision by bool("voice_vision", true)        // screenshot fallback when the screen can't be read
    var voiceControl by bool("voice_control", true)      // taps / scrolls / typing; off = talk only

    // ---- editor (1.5) ----
    var editorHeight by int("editor_height", 1080)
    var editorFps by int("editor_fps", 30)

    // ---- game sessions ----
    var gameEnabled by bool("game_enabled", false)
    var gameCocRiskOk by bool("game_coc_risk_ok", false)   // he read the Supercell ToS warning
    var gameMinutes by int("game_minutes", 10)
    var gameVision by bool("game_vision", true)
    var gameVisionProvider: String
        get() = p.getString("game_vision_provider", "GEMINI") ?: "GEMINI"
        set(v) = p.edit().putString("game_vision_provider", v).apply()
    var gameVisionModel: String
        get() = p.getString("game_vision_model", "") ?: ""
        set(v) = p.edit().putString("game_vision_model", v.trim()).apply()
    var gameStepSeconds by int("game_step_s", 4)

    // ---- Advanced: Mac bridge (off unless switched on, the app works without it) ----
    var bridgeEnabled by bool("bridge_enabled", false)
    var bridgeUrl: String
        get() = p.getString("bridge_url", "") ?: ""
        set(v) = p.edit().putString("bridge_url", v.trim()).apply()
    var bridgeToken: String
        get() = secure.get("bridge_token")
        set(v) = secure.put("bridge_token", v.trim())
    var bridgeJobs by bool("bridge_jobs", true)

    fun engineConfig() = EngineConfig(
        repeats = repeats.coerceIn(0, 5),
        gapMinutes = gapMinutes.coerceIn(1, 60),
        briefEnabled = briefEnabled,
        briefTime = parseTime(briefTime) ?: LocalTime.of(7, 0),
    )

    private fun bool(key: String, def: Boolean) = object : kotlin.properties.ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = p.getBoolean(key, def)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Boolean) =
            p.edit().putBoolean(key, value).apply()
    }

    private fun int(key: String, def: Int) = object : kotlin.properties.ReadWriteProperty<Any?, Int> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = p.getInt(key, def)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Int) =
            p.edit().putInt(key, value).apply()
    }

    companion object {
        fun parseTime(s: String): LocalTime? {
            val m = Regex("""^(\d{1,2})[:.](\d{2})$""").find(s.trim()) ?: return null
            val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
            return if (h in 0..23 && mi in 0..59) LocalTime.of(h, mi) else null
        }
    }
}
