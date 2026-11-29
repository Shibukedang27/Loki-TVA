package com.loki.agent.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.Crop
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.SingleColorLut
import androidx.media3.effect.TextOverlay
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.google.common.collect.ImmutableList
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Renders a Project with Media3 Transformer.
 * Time-based effects (fades, zoom, keyframes, text timing) measure time from the first frame they see,
 * so they don't depend on how Media3 offsets timestamps inside a sequence.
 */
@UnstableApi
class VideoExporter(private val ctx: Context) {
    private val cancel = AtomicBoolean(false)
    fun cancel() = cancel.set(true)

    /** Local time base: ms since the first frame this effect saw, plus [offsetMs]. */
    private class Clock(private val offsetMs: Long) {
        private var first = Long.MIN_VALUE
        fun ms(ptsUs: Long): Long { if (first == Long.MIN_VALUE) first = ptsUs; return (ptsUs - first) / 1000 + offsetMs }
    }

    private fun volume(v: Float): AudioProcessor = ChannelMixingAudioProcessor().apply {
        putChannelMixingMatrix(ChannelMixingMatrix.create(1, 1).scaleBy(v))
        putChannelMixingMatrix(ChannelMixingMatrix.create(2, 2).scaleBy(v))
    }

    private fun constantSpeed(s: Float) = object : SpeedProvider {
        override fun getSpeed(timeUs: Long) = s
        override fun getNextSpeedChangeTimeUs(timeUs: Long) = C.TIME_UNSET
    }

    private fun styled(t: TextItem): SpannableString {
        val sp = SpannableString(" ${t.text} ")
        val all = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        sp.setSpan(ForegroundColorSpan(t.color), 0, sp.length, all)
        if (Color.alpha(t.bg) > 0) sp.setSpan(BackgroundColorSpan(t.bg), 0, sp.length, all)
        sp.setSpan(AbsoluteSizeSpan(t.sizePx), 0, sp.length, all)
        if (t.style == TextStyle.TITLE) sp.setSpan(StyleSpan(Typeface.BOLD), 0, sp.length, all)
        return sp
    }

    /** A text shown from [TextItem.startMs] to [TextItem.endMs] on the timeline, with a short fade and optional keyframes. */
    private fun textOverlay(t: TextItem, timelineAt: Long): TextOverlay {
        val clock = Clock(timelineAt)
        val text = styled(t)
        return object : TextOverlay() {
            override fun getText(presentationTimeUs: Long) = text
            override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
                val now = clock.ms(presentationTimeUs)
                val vis = now >= t.startMs && now < t.endMs
                val a = if (!vis) 0f else minOf(1f, (now - t.startMs) / 150f, (t.endMs - now) / 150f).coerceIn(0f, 1f)
                val k = if (t.keys.isEmpty()) null else Timeline.keyAt(t.keys, now - t.startMs)
                return OverlaySettings.Builder()
                    .setAlphaScale(a)
                    .setBackgroundFrameAnchor((t.x + (k?.x ?: 0f)).coerceIn(-1f, 1f), (t.y + (k?.y ?: 0f)).coerceIn(-1f, 1f))
                    .setScale(k?.scale ?: 1f, k?.scale ?: 1f)
                    .setRotationDegrees(k?.rot ?: 0f)
                    .build()
            }
        }
    }

    private fun imageOverlay(o: Overlay, bmp: Bitmap, timelineAt: Long): BitmapOverlay {
        val clock = Clock(timelineAt)
        return object : BitmapOverlay() {
            override fun getBitmap(presentationTimeUs: Long) = bmp
            override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
                val now = clock.ms(presentationTimeUs)
                val k = if (o.keys.isEmpty()) null else Timeline.keyAt(o.keys, now - o.startMs)
                return OverlaySettings.Builder()
                    .setAlphaScale(if (now >= o.startMs && now < o.endMs) o.opacity.coerceIn(0f, 1f) else 0f)
                    .setBackgroundFrameAnchor((o.x + (k?.x ?: 0f)).coerceIn(-1f, 1f), (o.y + (k?.y ?: 0f)).coerceIn(-1f, 1f))
                    .setScale(k?.scale ?: 1f, k?.scale ?: 1f)
                    .setRotationDegrees(k?.rot ?: 0f)
                    .build()
            }
        }
    }

    private fun loadBitmap(path: String, maxW: Int): Bitmap? = try {
        val b = BitmapFactory.decodeFile(path)
        if (b == null) null else if (b.width <= maxW) b else Bitmap.createScaledBitmap(b, maxW, (b.height * maxW.toFloat() / b.width).toInt().coerceAtLeast(1), true)
    } catch (e: Exception) { null }

    /** The video items for the main track. */
    private fun mainItems(p: Project, w: Int, h: Int): List<EditedMediaItem> {
        val pieces = ExportPlan.pieces(p)
        val luts = HashMap<String, SingleColorLut?>()
        val stickers = p.overlays.filter { !it.isVideo }.associate { it.id to loadBitmap(it.src, (w * it.scale).toInt().coerceIn(16, w)) }
        return pieces.map { pc ->
            val c = p.clips[pc.clip]
            val first = pc.clipOutAt == 0L
            val media = if (c.isImage) MediaItem.Builder().setUri(Uri.fromFile(File(c.src))).setImageDurationMs(pc.srcTo - pc.srcFrom).build()
            else MediaItem.Builder().setUri(Uri.fromFile(File(c.src)))
                .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(pc.srcFrom).setEndPositionMs(pc.srcTo).build()).build()

            val audio = mutableListOf<AudioProcessor>()
            val video = mutableListOf<Effect>()
            if (p.fps <= 30 && !c.isImage) video += FrameDropEffect.createDefaultFrameDropEffect(30f)
            if (pc.speed != 1f && !c.isImage) {
                val pair = Effects.createExperimentalSpeedChangingEffect(constantSpeed(pc.speed))
                audio += pair.first; video += pair.second
            }
            val vol = if (c.mute) 0f else c.volume
            if (vol != 1f) audio += volume(vol)
            if (c.crop != CropRect()) video += Crop(c.crop.l * 2 - 1, c.crop.r * 2 - 1, 1 - c.crop.b * 2, 1 - c.crop.t * 2)
            video += Presentation.createForWidthAndHeight(w, h, Presentation.LAYOUT_SCALE_TO_FIT)

            // keyframes + zoom punch, in output frame space
            val zoom = first && c.transition == Transition.ZOOM
            if (c.keys.isNotEmpty() || zoom) {
                val clock = Clock(pc.clipOutAt)
                video += MatrixTransformation { pts ->
                    val t = clock.ms(pts)
                    val k = Timeline.keyAt(c.keys, t)
                    val s = k.scale * (if (zoom) Looks.zoomAt(t, c.transitionMs) else 1f)
                    Matrix().apply { postScale(s, s); if (k.rot != 0f) postRotate(k.rot); postTranslate(k.x, k.y) }
                }
            }
            // filter + dip-to-black/white, as one colour matrix
            val dip = first && (c.transition == Transition.FADE || c.transition == Transition.WHITE)
            if (c.filter != Filter.NONE || dip) {
                val base = Looks.mix(Looks.matrix(c.filter), c.filterAmount)
                val clock = Clock(pc.clipOutAt)
                video += RgbMatrix { pts, _ ->
                    if (!dip) base else { val (k, add) = Looks.transitionAt(c.transition, clock.ms(pts), c.transitionMs); Looks.fade(base, k, add) }
                }
            }
            c.lut?.let { path -> luts.getOrPut(path) { runCatching { SingleColorLut.createFromCube(CubeLut.parse(File(path).readText()).toArgbCube()) }.getOrNull() }?.let { video += it } }

            // texts and stickers that overlap this piece
            val pieceEnd = pc.timelineAt + pc.outMs
            val overlays = mutableListOf<TextureOverlay>()
            p.texts.filter { it.startMs < pieceEnd && it.endMs > pc.timelineAt }.forEach { overlays += textOverlay(it, pc.timelineAt) }
            p.overlays.filter { !it.isVideo && it.startMs < pieceEnd && it.endMs > pc.timelineAt }.forEach { o -> stickers[o.id]?.let { overlays += imageOverlay(o, it, pc.timelineAt) } }
            if (overlays.isNotEmpty()) video += OverlayEffect(ImmutableList.copyOf(overlays))

            EditedMediaItem.Builder(media).setEffects(Effects(audio, video)).apply {
                if (c.isImage) { setFrameRate(p.fps); setDurationUs((pc.srcTo - pc.srcFrom) * 1000) }
            }.build()
        }
    }

    private fun musicSequence(a: AudioItem, p: Project, end: Long): EditedMediaItemSequence? {
        val pcs = ExportPlan.music(a, Timeline.speech(p), p.duckTo, end)
        if (pcs.isEmpty()) return null
        return EditedMediaItemSequence(pcs.map { m ->
            val item = MediaItem.Builder().setUri(Uri.fromFile(File(a.src)))
                .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(m.fileFrom).setEndPositionMs(m.fileTo).build()).build()
            EditedMediaItem.Builder(item).setRemoveVideo(true).setEffects(Effects(listOf(volume(m.volume)), emptyList())).build()
        })
    }

    /** The whole edit as a Media3 Composition (also used by the editor's preview player). */
    fun composition(p: Project, previewHeight: Int? = null): Composition {
        val (w, h) = Timeline.outputSize(p.aspect, previewHeight ?: p.height)
        val end = ExportPlan.outMs(p)
        val seqs = mutableListOf(EditedMediaItemSequence(mainItems(p, w, h)))
        p.audio.forEach { a -> musicSequence(a, p, end)?.let { seqs += it } }
        return Composition.Builder(seqs).experimentalSetForceAudioTrack(true).build()
    }

    /**
     * Renders to [out]. Blocking; call off the main thread. [progress] gets 0..100.
     * Returns null on success or a short reason.
     */
    fun render(p: Project, out: File, progress: (Int) -> Unit = {}): String? {
        if (p.clips.isEmpty()) return "no clips"
        val missing = (p.clips.map { it.src } + p.audio.map { it.src }).firstOrNull { !File(it).canRead() }
        if (missing != null) return "a source file is missing (${File(missing).name})"
        cancel.set(false)
        val (w, h) = Timeline.outputSize(p.aspect, p.height)
        val composition = composition(p)
        val bitrate = when { h * w >= 1920 * 1080 && p.fps >= 60 -> 16_000_000; h * w >= 1920 * 1080 -> 10_000_000; else -> 6_000_000 }
        out.delete()
        val done = CountDownLatch(1)
        var error: String? = null
        val main = Handler(Looper.getMainLooper())
        var transformer: Transformer? = null
        main.post {
            try {
                transformer = Transformer.Builder(ctx)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(DefaultEncoderFactory.Builder(ctx).setEnableFallback(true)
                        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build()).build())
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, r: ExportResult) { done.countDown() }
                        override fun onError(composition: Composition, r: ExportResult, e: ExportException) { error = e.errorCodeName.lowercase().replace('_', ' '); done.countDown() }
                    }).build().also { it.start(composition, out.absolutePath) }
            } catch (e: Exception) { error = e.javaClass.simpleName; done.countDown() }
        }
        val holder = ProgressHolder()
        val started = System.currentTimeMillis()
        while (!done.await(500, TimeUnit.MILLISECONDS)) {
            if (cancel.get()) { main.post { transformer?.cancel() }; return "cancelled" }
            if (System.currentTimeMillis() - started > TimeUnit.MINUTES.toMillis(30)) { main.post { transformer?.cancel() }; return "export took too long" }
            main.post { transformer?.let { if (it.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) progress(holder.progress) } }
        }
        return error
    }
}
