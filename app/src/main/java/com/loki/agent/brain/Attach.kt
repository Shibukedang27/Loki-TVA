package com.loki.agent.brain

/**
 * Files he pushes into a chat. Each one rides in the message text as a marker
 * "[file: name | mime | size | path]" so every chat (main and bots) and the saved history keep it.
 * Right before a model call the newest message is expanded: images (and PDF pages) go to vision
 * models, text files go in as text, anything else stays as name + type + size.
 */
object Attach {
    data class File(val name: String, val mime: String, val size: Long, val path: String) {
        val isImage get() = mime.startsWith("image/")
        val isPdf get() = mime == "application/pdf" || name.endsWith(".pdf", true)
        val isText get() = mime.startsWith("text/") || mime in TEXT_MIMES || TEXT_EXT.any { name.endsWith(it, true) }
        fun marker() = "[file: ${name.replace('|', '/').replace(']', ')')} | $mime | $size | $path]"
    }

    private val TEXT_MIMES = setOf("application/json", "application/xml", "application/javascript", "application/csv", "application/x-yaml")
    private val TEXT_EXT = listOf(".txt", ".md", ".csv", ".json", ".xml", ".kt", ".java", ".py", ".js", ".ts", ".html", ".css", ".yaml", ".yml", ".log")
    private val MARKER = Regex("""\[file: ([^|\]]*) \| ([^|\]]*) \| (\d+) \| ([^\]]+)]""")
    const val MAX_TEXT = 6000
    const val MAX_IMAGES = 4

    fun parse(text: String): List<File> = MARKER.findAll(text).map { m ->
        File(m.groupValues[1].trim(), m.groupValues[2].trim(), m.groupValues[3].toLongOrNull() ?: 0, m.groupValues[4].trim())
    }.toList()

    /** The words he typed, without the markers. */
    fun strip(text: String): String = MARKER.replace(text, "").trim()

    fun compose(text: String, files: List<File>): String = (listOf(text.trim()) + files.map { it.marker() }).filter { it.isNotEmpty() }.joinToString("\n")

    fun human(size: Long): String = when {
        size >= 1_000_000 -> "%.1f MB".format(size / 1_000_000.0)
        size >= 1_000 -> "${size / 1000} KB"
        else -> "$size B"
    }

    /** How a file reads a file: image/PDF pages as data: URLs, text as a string. Android fills these in. */
    interface Loader {
        fun imageDataUrl(path: String): String?
        fun pdfPages(path: String, max: Int): List<String>
        fun text(path: String, max: Int): String?
    }

    /** Expands the newest user message's files. Older messages keep just the markers' names. */
    fun expand(msgs: List<ChatMsg>, loader: Loader): List<ChatMsg> {
        val i = msgs.indexOfLast { it.role == "user" }
        val out = msgs.mapIndexed { j, m -> if (j == i || parse(m.content).isEmpty()) m else m.copy(content = brief(m.content)) }
        if (i < 0) return out
        val files = parse(msgs[i].content)
        if (files.isEmpty()) return out
        val images = mutableListOf<String>()
        val notes = mutableListOf<String>()
        for (f in files) {
            val meta = "${f.name} (${f.mime}, ${human(f.size)})"
            when {
                f.isImage -> loader.imageDataUrl(f.path)?.takeIf { images.size < MAX_IMAGES }?.let { images += it; notes += "Attached photo: $meta (image included)" }
                    ?: run { notes += "Attached photo: $meta (couldn't be read)" }
                f.isPdf -> {
                    val pages = loader.pdfPages(f.path, (MAX_IMAGES - images.size).coerceAtLeast(0))
                    images += pages
                    notes += "Attached PDF: $meta" + if (pages.isNotEmpty()) " (first ${pages.size} page(s) included as images)" else ""
                }
                f.isText -> notes += "Attached file: $meta\n--- content ---\n" + (loader.text(f.path, MAX_TEXT) ?: "(couldn't be read)") + "\n--- end ---"
                else -> notes += "Attached file: $meta (only the name and type are known)"
            }
        }
        val words = strip(msgs[i].content).ifEmpty { "Have a look at what I attached." }
        return out.toMutableList().also { it[i] = ChatMsg("user", words + "\n\n" + notes.joinToString("\n"), images) }
    }

    /** An older message: "[photo.jpg attached]" instead of the full marker. */
    fun brief(text: String): String = MARKER.replace(text) { m -> "[${m.groupValues[1].trim()} attached]" }

    /** For models that can't see images: say so instead of sending them. */
    fun withoutImages(msgs: List<ChatMsg>): List<ChatMsg> = msgs.map {
        if (it.images.isEmpty()) it else it.copy(content = it.content + "\n(This model can't see images; answer from the file names and ask him to describe them if needed.)", images = emptyList())
    }

    /** A vision model for providers whose default chat model can't see images. */
    fun visionModel(baseUrl: String, model: String): String = when {
        baseUrl.contains("groq.com") -> "meta-llama/llama-4-scout-17b-16e-instruct"
        baseUrl.contains("nvidia.com") -> "meta/llama-3.2-11b-vision-instruct"
        else -> model
    }
}
