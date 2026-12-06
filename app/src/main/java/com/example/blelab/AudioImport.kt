package com.example.blelab

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import java.nio.ByteOrder

/** Turns any audio file Android can decode (mp3, aac, ogg, wav, flac...) into 8 kHz mono 16-bit samples. */
internal object AudioImport {
    private const val MAX_SECONDS = 1200 // 20 minutes

    fun displayName(context: Context, uri: Uri): String {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0) ?: "audio file"
            }
        } catch (e: Exception) {
            // fall through
        }
        return uri.lastPathSegment ?: "audio file"
    }

    /** Decodes the whole file in memory. Runs for a few seconds on long files, so call it off the main thread. */
    fun decode(context: Context, uri: Uri): ShortArray {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(context, uri, null)
            var track = -1
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                    track = i
                    fmt = f
                    break
                }
            }
            if (track < 0 || fmt == null) throw IllegalStateException("no audio track in that file")
            ex.selectTrack(track)
            val c = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec = c
            c.configure(fmt, null, null, 0)
            c.start()

            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floatOut = false
            val sink = Downsampler()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val ii = c.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val ib = c.getInputBuffer(ii)!!
                        val n = ex.readSampleData(ib, 0)
                        if (n < 0) {
                            c.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            c.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = c.dequeueOutputBuffer(info, 10_000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = c.outputFormat
                    rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    floatOut = Build.VERSION.SDK_INT >= 24 && of.containsKey("pcm-encoding") &&
                        of.getInteger("pcm-encoding") == AudioFormat.ENCODING_PCM_FLOAT
                    sink.setRate(rate)
                } else if (oi >= 0) {
                    val ob = c.getOutputBuffer(oi)!!
                    ob.position(info.offset)
                    ob.limit(info.offset + info.size)
                    ob.order(ByteOrder.nativeOrder())
                    if (sink.rate != rate) sink.setRate(rate)
                    if (floatOut) {
                        val fb = ob.asFloatBuffer()
                        while (fb.remaining() >= channels) {
                            var sum = 0f
                            for (k in 0 until channels) sum += fb.get()
                            sink.push((sum / channels * 32767f).coerceIn(-32768f, 32767f))
                        }
                    } else {
                        val sb = ob.asShortBuffer()
                        while (sb.remaining() >= channels) {
                            var sum = 0
                            for (k in 0 until channels) sum += sb.get()
                            sink.push(sum.toFloat() / channels)
                        }
                    }
                    c.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
                if (sink.size >= MAX_SECONDS * 8000) break
            }
            val pcm = sink.toArray()
            if (pcm.isEmpty()) throw IllegalStateException("the file decoded to no audio")
            return pcm
        } finally {
            try {
                codec?.stop()
            } catch (e: Exception) {
                // ignore
            }
            codec?.release()
            ex.release()
        }
    }

    /** Box-filter downsampler to 8 kHz: averages every source sample that falls inside one output sample. */
    private class Downsampler {
        var rate = 8000
            private set
        private var step = 1.0
        private var phase = 0.0
        private var acc = 0.0
        private var cnt = 0
        private var data = ShortArray(1 shl 16)
        var size = 0
            private set

        fun setRate(r: Int) {
            rate = r
            step = 8000.0 / r
        }

        fun push(sample: Float) {
            acc += sample
            cnt++
            phase += step
            if (phase >= 1.0) {
                phase -= 1.0
                if (size == data.size) data = data.copyOf(data.size * 2)
                data[size++] = (acc / cnt).toInt().coerceIn(-32768, 32767).toShort()
                acc = 0.0
                cnt = 0
            }
        }

        fun toArray(): ShortArray = data.copyOf(size)
    }
}

/** Feeds an imported file to the transmitter in real time (one frame per frame period, 20 or 40 ms), looping if asked. */
internal class PcmFileSource(
    private val pcm: ShortArray,
    private val loop: () -> Boolean
) : FrameSource {
    private var pos = 0
    private var next = 0L
    private var periodNs = 40_000_000L

    override fun open(frameSamples: Int): Boolean {
        periodNs = frameSamples * 1_000_000_000L / 8000
        next = System.nanoTime()
        return pcm.isNotEmpty()
    }

    override fun readFrame(out: ShortArray): Boolean {
        if (pos >= pcm.size) {
            if (loop() && pcm.isNotEmpty()) pos = 0 else return false
        }
        val wait = next - System.nanoTime()
        if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
        next += periodNs
        if (next < System.nanoTime() - 200_000_000L) next = System.nanoTime() // fell behind: do not rush to catch up
        val n = minOf(out.size, pcm.size - pos)
        System.arraycopy(pcm, pos, out, 0, n)
        for (i in n until out.size) out[i] = 0
        pos += n
        return true
    }

    override fun close() {}
}
