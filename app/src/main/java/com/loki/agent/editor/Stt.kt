package com.loki.agent.editor

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import org.vosk.Model
import org.vosk.Recognizer
import java.nio.ByteOrder

/**
 * Speech to text for a clip's own audio with Vosk, fully on the phone.
 * Decodes the audio track with MediaCodec, mixes to mono, resamples to 16 kHz and feeds the recogniser.
 */
object Stt {
    const val RATE = 16_000

    /** Words (source ms) heard between [fromMs] and [toMs] of [path]. Empty if there's no audio track. */
    fun words(model: Model, path: String, fromMs: Long, toMs: Long, stop: () -> Boolean = { false }): List<Word> {
        val ex = MediaExtractor()
        val out = mutableListOf<Word>()
        try {
            ex.setDataSource(path)
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return emptyList()
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            ex.seekTo(fromMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0); codec.start()
            val rec = Recognizer(model, RATE.toFloat()).apply { setWords(true) }
            var baseMs = -1L
            var srcRate = rate
            val info = MediaCodec.BufferInfo()
            var inDone = false; var outDone = false
            var carry = 0.0
            try {
                while (!outDone && !stop()) {
                    if (!inDone) {
                        val i = codec.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val buf = codec.getInputBuffer(i)!!
                            val n = ex.readSampleData(buf, 0)
                            if (n < 0 || ex.sampleTime > toMs * 1000) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                            else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, 10_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        codec.outputFormat.let { srcRate = it.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = it.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }
                    } else if (o >= 0) {
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                        val ptsMs = info.presentationTimeUs / 1000
                        if (info.size > 0 && ptsMs >= fromMs - 50) {
                            if (baseMs < 0) baseMs = ptsMs
                            val sb = codec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val frames = sb.remaining() / channels
                            // mono + nearest-neighbour resample to 16 kHz (fine for speech)
                            val step = srcRate / RATE.toDouble()
                            val pcm = ShortArray(((frames - carry) / step).toInt().coerceAtLeast(0) + 1)
                            var k = 0; var pos = carry
                            while (pos < frames && k < pcm.size) {
                                val f = pos.toInt(); var sum = 0
                                for (c in 0 until channels) sum += sb.get(f * channels + c)
                                pcm[k++] = (sum / channels).toShort(); pos += step
                            }
                            carry = pos - frames
                            if (rec.acceptWaveForm(pcm, k)) out += Captions.fromVosk(rec.result, baseMs)
                        }
                        codec.releaseOutputBuffer(o, false)
                    }
                }
                out += Captions.fromVosk(rec.finalResult, if (baseMs >= 0) baseMs else fromMs)
            } finally { rec.close(); codec.stop(); codec.release() }
        } catch (e: Exception) {
            // unreadable audio: no captions for this clip
        } finally { ex.release() }
        return out.filter { it.startMs >= fromMs - 100 && it.endMs <= toMs + 100 }
    }
}
