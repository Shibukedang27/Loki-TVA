package com.loki.agent.data

import android.content.Context
import com.loki.agent.brain.LlmEndpoint
import com.loki.agent.core.EngineConfig
import java.time.LocalTime

/** All user settings. Secrets (keys, owner number) go through SecureStore. */
class Settings(context: Context) {
    private val p = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secure = SecureStore(context)

    var ownerNumber: String
        get() = secure.get("owner_number")
        set(v) = secure.put("owner_number", v.trim())
    var ownerName: String
        get() = p.getString("owner_name", "Mithilesh") ?: "Mithilesh"
        set(v) = p.edit().putString("owner_name", v.trim()).apply()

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

    var macUrl: String
        get() = p.getString("mac_url", "") ?: ""
        set(v) = p.edit().putString("mac_url", v.trim()).apply()
    var macModel: String
        get() = p.getString("mac_model", "qwen2.5:7b") ?: "qwen2.5:7b"
        set(v) = p.edit().putString("mac_model", v.trim()).apply()
    var groqKey: String
        get() = secure.get("groq_key")
        set(v) = secure.put("groq_key", v.trim())
    var groqModel: String
        get() = p.getString("groq_model", "llama-3.1-8b-instant") ?: "llama-3.1-8b-instant"
        set(v) = p.edit().putString("groq_model", v.trim()).apply()
    var nvidiaKey: String
        get() = secure.get("nvidia_key")
        set(v) = secure.put("nvidia_key", v.trim())
    var nvidiaModel: String
        get() = p.getString("nvidia_model", "meta/llama-3.1-8b-instruct") ?: "meta/llama-3.1-8b-instruct"
        set(v) = p.edit().putString("nvidia_model", v.trim()).apply()

    var vaultAutoLockSeconds by int("vault_autolock", 120)

    /** Mac bridge (mac/loki_bridge.py), e.g. http://100.x.y.z:8765 */
    var bridgeUrl: String
        get() = p.getString("bridge_url", "") ?: ""
        set(v) = p.edit().putString("bridge_url", v.trim()).apply()
    var bridgeToken: String
        get() = secure.get("bridge_token")
        set(v) = secure.put("bridge_token", v.trim())
    var bridgeJobs by bool("bridge_jobs", true)

    fun endpoints(): List<LlmEndpoint> = buildList {
        if (macUrl.isNotBlank()) add(LlmEndpoint("Mac", macUrl, null, macModel))
        val g = groqKey
        if (g.isNotBlank()) add(LlmEndpoint("Groq", "https://api.groq.com/openai/v1", g, groqModel))
        val n = nvidiaKey
        if (n.isNotBlank()) add(LlmEndpoint("NVIDIA", "https://integrate.api.nvidia.com/v1", n, nvidiaModel))
    }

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
