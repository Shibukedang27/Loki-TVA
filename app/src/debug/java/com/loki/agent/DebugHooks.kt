package com.loki.agent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.media3.common.util.UnstableApi
import com.loki.agent.editor.AndroidEditorEnv
import com.loki.agent.editor.AudioItem
import com.loki.agent.editor.Captions
import com.loki.agent.editor.Clip
import com.loki.agent.editor.Filter
import com.loki.agent.editor.Key
import com.loki.agent.editor.Ops
import com.loki.agent.editor.RampPreset
import com.loki.agent.editor.TextItem
import com.loki.agent.editor.TextStyle
import com.loki.agent.editor.Timeline
import com.loki.agent.editor.Transition
import com.loki.agent.voice.Speech
import com.loki.agent.voice.SpeechModel
import com.loki.agent.voice.VoiceCommands
import org.vosk.Recognizer
import java.io.File

/**
 * adb shell am broadcast -n com.loki.agent.debug/com.loki.agent.DebugHooks -a SPEECH_SETUP
 * adb shell am broadcast -n com.loki.agent.debug/com.loki.agent.DebugHooks -a VOICE_SMOKE
 * adb shell am broadcast -n com.loki.agent.debug/com.loki.agent.DebugHooks -a EDITOR_SMOKE
 * Results go to logcat with tag LokiSmoke.
 */
@UnstableApi
class DebugHooks : BroadcastReceiver() {
    private fun log(s: String) { Log.i("LokiSmoke", s) }

    override fun onReceive(ctx: Context, intent: Intent) {
        val pending = goAsync()
        Thread {
            try {
                when (intent.action) {
                    "SPEECH_SETUP" -> {
                        val m = Speech.files(ctx)
                        if (!m.ready) {
                            val root = File(ctx.filesDir, "speech").apply { mkdirs() }
                            val tmp = File(root, "unpack").apply { deleteRecursively(); mkdirs() }
                            val n = SpeechModel.unzip(File("/data/local/tmp/vosk-in.zip"), tmp)
                            File(tmp, SpeechModel.NAME).renameTo(m.dir); tmp.deleteRecursively()
                            log("unzipped $n files")
                        }
                        log("speech ready=${m.ready}")
                    }
                    "VOICE_SMOKE" -> {
                        val t0 = System.currentTimeMillis()
                        val model = Speech.acquire(ctx) ?: run { log("VOICE FAIL no model"); return@Thread }
                        log("model loaded in ${System.currentTimeMillis() - t0} ms")
                        for (f in listOf("wake.wav", "speech.wav")) {
                            val pcm = File("/data/local/tmp/$f").readBytes().drop(44).toByteArray()
                            val g = Recognizer(model, 16000f, VoiceCommands.grammarJson(VoiceCommands.WAKE_GRAMMAR))
                            g.acceptWaveForm(pcm, pcm.size)
                            val free = Recognizer(model, 16000f)
                            free.acceptWaveForm(pcm, pcm.size)
                            log("VOICE $f wake-grammar=${g.finalResult.replace("\n", " ")} free=${free.finalResult.replace("\n", " ")}")
                            g.close(); free.close()
                        }
                        Speech.release()
                        log("VOICE OK")
                    }
                    "EDITOR_SMOKE" -> {
                        val env = AndroidEditorEnv(ctx)
                        var p = env.store.create("Smoke test")
                        val src = env.importFile(p.id, "/data/local/tmp/clip.mp4")!!
                        val len = env.probe(src)!!
                        log("probe $len ms")
                        p = Ops.addClip(p, Clip(Ops.newId("c"), src, len, transition = Transition.FADE, filter = Filter.WARM, keys = listOf(Key(0), Key(2_000, scale = 1.3f))))
                        p = Ops.split(p, 3_000)
                        p = Ops.ramp(p, p.clips[1].id, RampPreset.HERO)
                        p = Ops.transition(p, p.clips[1].id, Transition.ZOOM)
                        p = Ops.addText(p, TextItem(Ops.newId("t"), "SMOKE TEST", 0, 2_000, y = 0.7f, sizePx = 60, style = TextStyle.TITLE))
                        val t0 = System.currentTimeMillis()
                        val words = env.transcribe(p)
                        log("transcribe ${System.currentTimeMillis() - t0} ms: ${words?.values?.flatten()?.joinToString(" ") { it.text }}")
                        if (words != null) p = Ops.captions(p, Captions.place(p, words))
                        val music = env.importFile(p.id, "/data/local/tmp/music.m4a")!!
                        p = Ops.addAudio(p, AudioItem(Ops.newId("a"), music, env.probe(music)!!, volume = 0.6f))
                        p = Ops.export(p, intent.getIntExtra("h", 720), intent.getIntExtra("fps", 30))
                        p = env.store.save(p)
                        log("project ${p.clips.size} clips, ${p.texts.size} texts, total ${Timeline.totalMs(p)} ms")
                        val t1 = System.currentTimeMillis()
                        val r = env.export(p) { if (it % 20 == 0) log("progress $it") }
                        log("EDITOR export -> $r in ${System.currentTimeMillis() - t1} ms")
                    }
                }
            } catch (e: Throwable) {
                log("FAIL ${e.javaClass.name}: ${e.message}\n${Log.getStackTraceString(e).take(2000)}")
            } finally { pending.finish() }
        }.start()
    }
}
