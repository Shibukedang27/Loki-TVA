package com.loki.agent.brain.local

/** Models offered on the download screen. Sizes and SHA-256 come from the Hugging Face file listing. */
data class ModelPreset(
    val id: String,
    val label: String,
    val fileName: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String,
    val note: String,
) {
    val sizeText: String get() = "%.2f GB".format(sizeBytes / 1_000_000_000.0)
}

object ModelPresets {
    val ALL = listOf(
        ModelPreset(
            "qwen2.5-3b", "Qwen2.5 3B Instruct (Q4_K_M)", "qwen2.5-3b-instruct-q4_k_m.gguf",
            "https://huggingface.co/Qwen/Qwen2.5-3B-Instruct-GGUF/resolve/main/qwen2.5-3b-instruct-q4_k_m.gguf",
            2_104_932_768, "626b4a6678b86442240e33df819e00132d3ba7dddfe1cdc4fbb18e0a9615c62d",
            "Default. Good all-rounder, handles English and Hinglish okay.",
        ),
        ModelPreset(
            "gemma3-4b", "Gemma 3 4B it (Q4_K_M)", "gemma-3-4b-it-Q4_K_M.gguf",
            "https://huggingface.co/ggml-org/gemma-3-4b-it-GGUF/resolve/main/gemma-3-4b-it-Q4_K_M.gguf",
            2_489_757_856, "882e8d2db44dc554fb0ea5077cb7e4bc49e7342a1f0da57901c0802ea21a0863",
            "Best writing of the three, a bit slower and bigger.",
        ),
        ModelPreset(
            "llama3.2-3b", "Llama 3.2 3B Instruct (Q4_K_M)", "llama-3.2-3b-instruct-q4_k_m.gguf",
            "https://huggingface.co/hugging-quants/Llama-3.2-3B-Instruct-Q4_K_M-GGUF/resolve/main/llama-3.2-3b-instruct-q4_k_m.gguf",
            2_019_373_920, "c55a83bfb6396799337853ca69918a0b9bbb2917621078c34570bc17d20fd7a1",
            "Similar to Qwen, sometimes follows short instructions better.",
        ),
        ModelPreset(
            "qwen2.5-1.5b", "Qwen2.5 1.5B Instruct (Q4_K_M), light", "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
            1_117_320_736, "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e",
            "Half the size and about twice as fast, but noticeably dumber.",
        ),
    )
    val DEFAULT = ALL.first()

    fun byId(id: String) = ALL.firstOrNull { it.id == id }
}
