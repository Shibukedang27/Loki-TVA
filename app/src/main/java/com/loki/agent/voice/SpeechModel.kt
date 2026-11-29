package com.loki.agent.voice

import com.loki.agent.brain.local.DownloadResult
import com.loki.agent.brain.local.ModelDownloader
import java.io.File
import java.util.zip.ZipInputStream

/**
 * The offline speech model (Vosk small Indian English, Apache 2.0, ~37 MB zip / ~57 MB unpacked).
 * Used for the wake word, voice commands and video captions. Nothing is sent anywhere.
 */
class SpeechModel(private val root: File) {
    companion object {
        const val NAME = "vosk-model-small-en-in-0.4"
        const val URL = "https://alphacephei.com/vosk/models/$NAME.zip"
        const val SIZE = 37_573_330L
        const val SHA256 = "20663dcac4d5cb783a579c54d98339344a688e4ec6e1b4a4b059fd1235454cc7"
        const val LABEL = "Vosk small en-IN 0.4 · 38 MB"

        /** Unzips [zip] into [into], refusing entries that would land outside it. Returns the file count. */
        fun unzip(zip: File, into: File): Int {
            val base = into.canonicalFile
            var n = 0
            ZipInputStream(zip.inputStream().buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val f = File(base, e.name).canonicalFile
                    require(f.path.startsWith(base.path + File.separator) || f == base) { "bad zip entry ${e.name}" }
                    if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { z.copyTo(it) }; n++ }
                }
            }
            return n
        }
    }

    val dir = File(root, NAME)
    val ready get() = File(dir, "am/final.mdl").isFile && File(dir, "conf/model.conf").isFile

    /** Downloads (resumable), checks the hash, unpacks. Returns null when ready, otherwise the reason. Blocking. */
    fun install(progress: (Long, Long) -> Unit = { _, _ -> }, stop: () -> Boolean = { false }): String? {
        if (ready) return null
        val zip = File(root, "$NAME.zip")
        when (val r = ModelDownloader(URL, zip, SIZE, SHA256).run(progress, stop)) {
            is DownloadResult.Done -> {}
            is DownloadResult.Failed -> return r.reason
            DownloadResult.Stopped -> return "stopped"
        }
        val tmp = File(root, "unpack").apply { deleteRecursively(); mkdirs() }
        return try {
            unzip(zip, tmp)
            val inner = File(tmp, NAME)
            if (!File(inner, "am/final.mdl").isFile) return "the model zip looks wrong"
            dir.deleteRecursively()
            if (!inner.renameTo(dir)) inner.copyRecursively(dir, overwrite = true)
            zip.delete()
            null
        } catch (e: Exception) { "couldn't unpack (${e.javaClass.simpleName})" } finally { tmp.deleteRecursively() }
    }

    fun remove() { dir.deleteRecursively(); File(root, "$NAME.zip").delete(); File(root, "$NAME.zip.part").delete() }
}
