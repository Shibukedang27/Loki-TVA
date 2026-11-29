package com.loki.agent.game

import android.content.ContentValues
import android.content.Context
import android.graphics.Color
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.Presentation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.TextureOverlay
import androidx.media3.effect.TextOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Applies an EditPlan with Media3 Transformer and saves the short to Movies/Loki. Blocking, off the main thread. */
@UnstableApi
object GameEditor {
    private fun overlay(text: String, top: Boolean): TextOverlay {
        val sp = SpannableString(" $text ")
        sp.setSpan(ForegroundColorSpan(Color.WHITE), 0, sp.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sp.setSpan(BackgroundColorSpan(0xB0000000.toInt()), 0, sp.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sp.setSpan(AbsoluteSizeSpan(if (top) 64 else 48), 0, sp.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val settings = OverlaySettings.Builder()
            .setBackgroundFrameAnchor(0f, if (top) 0.8f else -0.75f)
            .build()
        return TextOverlay.createStaticTextOverlay(sp, settings)
    }

    /** Returns the saved video's name, or an error message starting with "!" */
    fun export(ctx: Context, input: File, plan: EditPlan, name: String): String {
        if (!plan.ok) return "!nothing worth keeping (all idle)"
        val items = plan.clips.mapIndexed { i, c ->
            val clip = MediaItem.Builder().setUri(android.net.Uri.fromFile(input))
                .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(c.startMs).setEndPositionMs(c.endMs).build())
                .build()
            // which caption sits on this clip (out timeline)
            val outStart = plan.clips.take(i).sumOf { it.outMs }
            val caption = plan.captions.firstOrNull { it.atMs >= outStart && it.atMs < outStart + c.outMs }?.text
            val overlays = buildList {
                if (i == 0 && plan.title.isNotBlank()) add(overlay(plan.title, true))
                if (caption != null) add(overlay(caption, false))
            }
            val video = buildList<androidx.media3.common.Effect> {
                if (c.speed != 1f) add(SpeedChangeEffect(c.speed))
                add(Presentation.createForWidthAndHeight(plan.width, plan.height, Presentation.LAYOUT_SCALE_TO_FIT))
                if (overlays.isNotEmpty()) add(OverlayEffect(ImmutableList.copyOf<TextureOverlay>(overlays)))
            }
            EditedMediaItem.Builder(clip).setRemoveAudio(true).setEffects(Effects(emptyList(), video)).build()
        }
        val out = File(ctx.cacheDir, "game-short.mp4").apply { delete() }
        val done = CountDownLatch(1)
        var error: String? = null
        Handler(Looper.getMainLooper()).post {
            try {
                Transformer.Builder(ctx).addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, r: ExportResult) { done.countDown() }
                    override fun onError(composition: Composition, r: ExportResult, e: ExportException) { error = e.errorCodeName; done.countDown() }
                }).build().start(Composition.Builder(EditedMediaItemSequence(items)).build(), out.absolutePath)
            } catch (e: Exception) { error = e.javaClass.simpleName; done.countDown() }
        }
        if (!done.await(20, TimeUnit.MINUTES)) return "!export took too long"
        error?.let { return "!$it" }
        return save(ctx, out, name)
    }

    /** Copies a finished mp4 into Movies/Loki through MediaStore (no storage permission needed). */
    fun save(ctx: Context, file: File, name: String): String {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Loki")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val cr = ctx.contentResolver
        val uri = cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return "!couldn't create the video file"
        cr.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } }
        cr.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        file.delete()
        return "Movies/Loki/$name"
    }
}
