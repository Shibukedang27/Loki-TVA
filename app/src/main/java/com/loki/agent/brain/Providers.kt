package com.loki.agent.brain

/** The places Loki can get an answer from. Order in Settings decides who goes first. */
enum class ProviderId(val label: String, val baseUrl: String, val defaultModel: String, val needsKey: Boolean) {
    LOCAL("On-device", "", "local", false),
    GROQ("Groq", "https://api.groq.com/openai/v1", "llama-3.1-8b-instant", true),
    GEMINI("Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash", true),
    NVIDIA("NVIDIA NIM", "https://integrate.api.nvidia.com/v1", "meta/llama-3.1-8b-instruct", true),
    CUSTOM("Custom URL", "", "qwen2.5:7b", false),
}

data class ProviderConfig(val id: ProviderId, val baseUrl: String, val apiKey: String, val model: String) {
    /** Set up enough to try? (on-device is checked separately: needs a model file) */
    val usable: Boolean
        get() = when (id) {
            ProviderId.LOCAL -> true
            ProviderId.CUSTOM -> baseUrl.startsWith("http://") || baseUrl.startsWith("https://")
            else -> apiKey.isNotBlank()
        }

    override fun toString() = "ProviderConfig(${id.name}, $baseUrl, key=${if (apiKey.isBlank()) "none" else "set"}, $model)"
}

/** Something that can answer a chat. Remote ones wrap LlmClient, the local one wraps llama.cpp. */
fun interface ChatBackend {
    fun chat(msgs: List<ChatMsg>, maxTokens: Int): String
}

object ProviderChain {
    val DEFAULT_ORDER = listOf(ProviderId.LOCAL, ProviderId.GROQ, ProviderId.GEMINI, ProviderId.NVIDIA, ProviderId.CUSTOM)

    /** Reads the saved order. Unknown names are dropped and missing providers go on the end. */
    fun parseOrder(saved: String?): List<ProviderId> {
        if (saved.isNullOrBlank()) return DEFAULT_ORDER
        val ids = saved.split(',').mapNotNull { n -> ProviderId.entries.firstOrNull { it.name == n.trim().uppercase() } }.distinct()
        return ids + DEFAULT_ORDER.filter { it !in ids }
    }

    fun moveUp(order: List<ProviderId>, id: ProviderId): List<ProviderId> {
        val i = order.indexOf(id)
        if (i <= 0) return order
        return order.toMutableList().also { it[i] = it[i - 1]; it[i - 1] = id }
    }

    fun moveDown(order: List<ProviderId>, id: ProviderId): List<ProviderId> {
        val i = order.indexOf(id)
        if (i < 0 || i == order.size - 1) return order
        return order.toMutableList().also { it[i] = it[i + 1]; it[i + 1] = id }
    }

    /**
     * Tries the providers in order. [backends] maps a provider to its backend, or null when it isn't
     * set up (no key, no model file). [only] limits the run to one provider (chat screen picker).
     * Error text has the keys cut out so it is safe to log.
     */
    fun run(
        configs: List<ProviderConfig>,
        backends: (ProviderConfig) -> ChatBackend?,
        msgs: List<ChatMsg>,
        maxTokens: Int = 400,
        only: ProviderId? = null,
    ): LlmResult {
        val list = if (only != null) configs.filter { it.id == only } else configs
        val errors = mutableListOf<String>()
        val secrets = configs.map { it.apiKey }
        for (c in list) {
            val b = if (c.usable) backends(c) else null
            if (b == null) {
                if (only != null) errors += "${c.id.label}: not set up"
                continue
            }
            try {
                val text = b.chat(msgs, maxTokens)
                if (text.isNotBlank()) return LlmResult.Ok(text, c.id.label)
                errors += "${c.id.label}: empty reply"
            } catch (e: Exception) {
                errors += Redact.secrets("${c.id.label}: ${e.javaClass.simpleName} ${e.message ?: ""}".trim(), secrets)
            }
        }
        if (errors.isEmpty()) errors += "No model set up. Download the on-device model or add a key in Settings."
        return LlmResult.Fail(errors)
    }
}

object Redact {
    private val keyLike = Regex("""(gsk_|nvapi-|AIza|sk-)[A-Za-z0-9_\-]{8,}""")

    /** Removes the given secrets and anything that looks like an API key. */
    fun secrets(text: String, secrets: Collection<String>): String {
        var t = text
        secrets.filter { it.length >= 6 }.forEach { t = t.replace(it, "[key]") }
        return keyLike.replace(t, "[key]")
    }
}
