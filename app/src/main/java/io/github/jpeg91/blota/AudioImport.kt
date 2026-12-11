package io.github.jpeg91.blota

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Turns any audio file Android can decode (mp3, aac, ogg, wav, flac...) into 8 kHz mono 16-bit samples.
 * With [decode]'s enhance option the file is also prepared for the speech codec: proper low-pass
 * filtering before the sample rate is cut (so high frequencies do not fold back as hiss), a 120 Hz
 * high-pass, level matching to normal speech loudness and a soft limiter against clipping.
 */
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
    fun decode(context: Context, uri: Uri, enhance: Boolean = false): ShortArray {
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
            val sink: Sink = if (enhance) SincSink() else Downsampler()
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
                    if (sink.currentRate() != rate) sink.setRate(rate)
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
                if (sink.count() >= MAX_SECONDS * 8000) break
            }
            val pcm = sink.toArray()
            if (pcm.isEmpty()) throw IllegalStateException("the file decoded to no audio")
            if (enhance) polish(pcm)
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

    private interface Sink {
        fun setRate(r: Int)
        fun currentRate(): Int
        fun count(): Int
        fun push(sample: Float)
        fun toArray(): ShortArray
    }

    /** Level matching and clean-up of the finished 8 kHz audio, done in place. */
    private fun polish(pcm: ShortArray) {
        // 2nd-order Butterworth high-pass at 120 Hz
        val w0 = 2 * PI * 120.0 / 8000.0
        val alpha = sin(w0) / (2 * 0.7071)
        val c = cos(w0)
        val a0 = 1 + alpha
        val b0 = (1 + c) / 2 / a0
        val b1 = -(1 + c) / a0
        val a1 = -2 * c / a0
        val a2 = (1 - alpha) / a0
        var x1 = 0.0
        var x2 = 0.0
        var y1 = 0.0
        var y2 = 0.0
        val f = FloatArray(pcm.size)
        for (i in pcm.indices) {
            val x = pcm[i].toDouble()
            val y = b0 * x + b1 * x1 + b0 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x
            y2 = y1; y1 = y
            f[i] = y.toFloat()
        }
        // loudness: average power of the 20 ms blocks that are not near-silent
        var power = 0.0
        var blocks = 0
        var i = 0
        while (i + 160 <= f.size) {
            var e = 0.0
            for (k in i until i + 160) e += f[k].toDouble() * f[k]
            e /= 160
            if (e > 100.0 * 100.0) { // louder than about -50 dBFS
                power += e
                blocks++
            }
            i += 160
        }
        val gain = if (blocks > 0) {
            (TARGET_RMS / sqrt(power / blocks)).toFloat().coerceIn(0.25f, 12f)
        } else {
            1f
        }
        // soft limiter: linear up to 24000, then rolls off towards full scale
        val knee = 24000f
        val room = 32767f - knee
        for (j in f.indices) {
            val v = f[j] * gain
            val a = abs(v)
            val o = if (a <= knee) v else (knee + room * tanh((a - knee) / room)) * (if (v < 0) -1f else 1f)
            pcm[j] = o.toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    private const val TARGET_RMS = 3000.0 // about -21 dBFS, typical for speech

    /**
     * Windowed-sinc low-pass (3.6 kHz, 6 zero crossings each side, Hann window) and resampling to
     * 8 kHz in one step. Streaming: keeps only the few dozen source samples the filter needs.
     */
    private class SincSink : Sink {
        private var rate = 8000
        private var ratio = 1.0 // source samples per output sample
        private var hw = 6.0 // half width of the filter, in source samples
        private var table = FloatArray(0)
        private var buf = FloatArray(1 shl 12)
        private var base = 0L // absolute index of buf[0]
        private var n = 0 // samples in buf
        private var p = 0.0 // absolute source position of the next output sample
        private var data = ShortArray(1 shl 16)
        private var size = 0

        init {
            setRate(8000)
        }

        override fun currentRate() = rate

        override fun count() = size

        override fun setRate(r: Int) {
            rate = r
            ratio = r / 8000.0
            val cutoff = minOf(3600.0 / r, 0.45) // cycles per source sample
            hw = CROSSINGS / (2 * cutoff)
            table = FloatArray((2 * hw * RES).toInt() + 2) { k ->
                val x = k.toDouble() / RES - hw
                val u = 2 * cutoff * x
                val sinc = if (abs(u) < 1e-9) 1.0 else sin(PI * u) / (PI * u)
                val win = if (abs(x) >= hw) 0.0 else 0.5 + 0.5 * cos(PI * x / hw)
                (2 * cutoff * sinc * win).toFloat()
            }
            base = 0
            n = 0
            p = 0.0
        }

        override fun push(sample: Float) {
            if (n == buf.size) {
                val drop = (Math.floor(p - hw).toLong() - base).coerceIn(0L, n.toLong()).toInt()
                if (drop > 0) {
                    System.arraycopy(buf, drop, buf, 0, n - drop)
                    n -= drop
                    base += drop
                } else {
                    buf = buf.copyOf(buf.size * 2)
                }
            }
            buf[n++] = sample
            while (p + hw < base + n) {
                val lo = maxOf(Math.ceil(p - hw).toLong(), base)
                val hi = Math.floor(p + hw).toLong()
                var acc = 0.0
                var wsum = 0.0
                var a = lo
                while (a <= hi) {
                    val idx = ((a - p + hw) * RES + 0.5).toInt()
                    val w = table[idx.coerceIn(0, table.size - 1)]
                    acc += w * buf[(a - base).toInt()]
                    wsum += w
                    a++
                }
                val v = if (wsum > 1e-6) acc / wsum else 0.0
                if (size == data.size) data = data.copyOf(data.size * 2)
                data[size++] = v.toInt().coerceIn(-32768, 32767).toShort()
                p += ratio
            }
        }

        override fun toArray(): ShortArray = data.copyOf(size)

        private companion object {
            const val CROSSINGS = 6.0
            const val RES = 256 // table entries per source sample
        }
    }

    /** Box-filter downsampler to 8 kHz: averages every source sample that falls inside one output sample. */
    private class Downsampler : Sink {
        var rate = 8000
            private set
        private var step = 1.0
        private var phase = 0.0
        private var acc = 0.0
        private var cnt = 0
        private var data = ShortArray(1 shl 16)
        var size = 0
            private set

        override fun currentRate() = rate

        override fun count() = size

        override fun setRate(r: Int) {
            rate = r
            step = 8000.0 / r
        }

        override fun push(sample: Float) {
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

        override fun toArray(): ShortArray = data.copyOf(size)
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
