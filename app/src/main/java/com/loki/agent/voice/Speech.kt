package com.loki.agent.voice

import android.content.Context
import org.vosk.Model
import java.io.File

/** One shared Vosk model for the voice service and captions (it takes ~60 MB of RAM, so load it once). */
object Speech {
    const val RATE = 16_000
    @Volatile private var model: Model? = null
    private var users = 0

    fun files(ctx: Context) = SpeechModel(File(ctx.filesDir, "speech"))

    /** Loads on first use. Null when the model isn't downloaded or fails to load. Pair with [release]. */
    @Synchronized fun acquire(ctx: Context): Model? {
        val f = files(ctx)
        if (!f.ready) return null
        if (model == null) model = try { Model(f.dir.absolutePath) } catch (e: Throwable) { null }
        if (model != null) users++
        return model
    }

    @Synchronized fun release() {
        users = (users - 1).coerceAtLeast(0)
        if (users == 0) { try { model?.close() } catch (e: Throwable) {}; model = null }
    }
}
