package io.github.jpeg91.blota

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import java.util.Random

// Voice Lab: record a few seconds, push it through a codec in packet-sized batches, drop packets at a
// chosen rate, and play the result. Nothing here uses Bluetooth; it answers "what does this packet
// length and loss rate sound like?".
//
// Two clip slots, A and B, make it an A/B listening tool: record each with different microphone
// clean-up (noise suppression, auto gain, high-pass), or make B from A with the software high-pass,
// then play them back to back through the same codec with the same packet losses.

@Suppress("DEPRECATION")
@SuppressLint("MissingPermission")
internal class VoiceLab(
    private val handler: Handler,
    private val say: (String) -> Unit,
    private val status: (String) -> Unit
) {
    private val clips = arrayOf(ShortArray(0), ShortArray(0))
    private val labels = arrayOf("", "")

    @Volatile
    private var busy = false

    private class Result(val samples: ShortArray, val info: String)

    private fun setStatus(s: String) {
        handler.post { status(s) }
    }

    private fun finish(msg: String) {
        handler.post {
            busy = false
            status(msg)
        }
    }

    // ------------------------------------------------------------ record

    private fun slotName(slot: Int) = if (slot == 0) "A" else "B"

    /** One line per clip: what it was recorded with and how long it is. */
    fun clipSummary(): String {
        val sb = StringBuilder()
        for (i in 0..1) {
            sb.append("\n").append(slotName(i)).append(": ")
            if (clips[i].isEmpty()) sb.append("empty") else {
                sb.append("%.1f".format(clips[i].size / 8000.0)).append(" s, ").append(labels[i])
            }
        }
        return sb.toString()
    }

    fun record(seconds: Int, slot: Int, noiseSuppress: Boolean, autoGain: Boolean, highPass: Boolean) {
        if (busy) {
            say("voice lab is busy")
            return
        }
        busy = true
        val name = slotName(slot)
        setStatus("recording $name for $seconds s, speak now...")
        Thread {
            try {
                val notes = StringBuilder()
                val captured = capture(seconds, noiseSuppress, autoGain, highPass, notes)
                if (captured != null) {
                    val label = if (notes.isEmpty()) "no clean-up" else notes.toString()
                    handler.post {
                        clips[slot] = captured
                        labels[slot] = label
                        busy = false
                        status("recorded $name. Play it back, or run it through a codec.")
                    }
                } else {
                    finish("recording failed (microphone unavailable or sample rate unsupported)")
                }
            } catch (e: Exception) {
                finish("record error: ${e.javaClass.simpleName}: ${e.message}")
            }
        }.start()
    }

    /** Records through the same microphone reader the walkie-talkie uses, so the clean-up is identical. */
    private fun capture(
        seconds: Int,
        noiseSuppress: Boolean,
        autoGain: Boolean,
        highPass: Boolean,
        notes: StringBuilder
    ): ShortArray? {
        val mic = MicReader(noiseSuppress, autoGain, highPass) { m ->
            if (notes.isNotEmpty()) notes.append("; ")
            notes.append(m.removePrefix("mic: "))
        }
        if (!mic.open(FRAME)) return null
        val total = seconds * 8000
        val out = ShortArray(total)
        val frame = ShortArray(FRAME)
        var got = 0
        try {
            while (got < total) {
                if (!mic.readFrame(frame)) return null
                val n = minOf(FRAME, total - got)
                System.arraycopy(frame, 0, out, got, n)
                got += n
            }
        } finally {
            mic.close()
        }
        return out
    }

    /** Copies A into B with the same 120 Hz high-pass the microphone option uses: a fair test on one recording. */
    fun copyAToBWithHighPass() {
        if (busy) {
            say("voice lab is busy")
            return
        }
        val a = clips[0]
        if (a.isEmpty()) {
            setStatus("record A first")
            return
        }
        clips[1] = highPass(a)
        labels[1] = "A with the software high-pass applied"
        setStatus("B is now A with the high-pass applied. Play A then B.")
    }

    private fun highPass(x: ShortArray): ShortArray {
        val w0 = 2 * Math.PI * 120.0 / 8000.0
        val alpha = Math.sin(w0) / (2 * 0.7071)
        val c = Math.cos(w0)
        val a0 = 1 + alpha
        val b0 = (1 + c) / 2 / a0
        val b1 = -(1 + c) / a0
        val a1 = -2 * c / a0
        val a2 = (1 - alpha) / a0
        var x1 = 0.0
        var x2 = 0.0
        var y1 = 0.0
        var y2 = 0.0
        return ShortArray(x.size) { i ->
            val v = x[i].toDouble()
            val y = b0 * v + b1 * x1 + b0 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = v
            y2 = y1
            y1 = y
            y.toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    // ------------------------------------------------------------ playback

    private fun playBlocking(samples: ShortArray) {
        val minBuf = AudioTrack.getMinBufferSize(
            8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val track = AudioTrack(
            AudioManager.STREAM_MUSIC, 8000,
            AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, 16000), AudioTrack.MODE_STREAM
        )
        try {
            track.play()
            var off = 0
            while (off < samples.size) {
                val n = track.write(samples, off, minOf(2048, samples.size - off))
                if (n <= 0) break
                off += n
            }
            track.stop()
            Thread.sleep(1200) // let the buffered tail finish before release
        } finally {
            track.release()
        }
    }

    fun playOriginal(slot: Int) {
        if (clips[slot].isEmpty()) {
            setStatus("nothing recorded in ${slotName(slot)} yet")
            return
        }
        if (busy) {
            say("voice lab is busy")
            return
        }
        busy = true
        val data = clips[slot]
        setStatus("playing ${slotName(slot)} original...")
        Thread {
            try {
                playBlocking(data)
                finish("played ${slotName(slot)} original")
            } catch (e: Exception) {
                finish("playback error: ${e.javaClass.simpleName}: ${e.message}")
            }
        }.start()
    }

    fun playProcessed(slot: Int, label: String, batchMs: Int, lossPct: Int, repeatOnLoss: Boolean) {
        playSlots(listOf(slot), label, batchMs, lossPct, repeatOnLoss)
    }

    /** A, a short pause, then B: same codec, same packet size, same packets dropped. */
    fun playBoth(label: String, batchMs: Int, lossPct: Int, repeatOnLoss: Boolean) {
        playSlots(listOf(0, 1), label, batchMs, lossPct, repeatOnLoss)
    }

    private fun playSlots(slots: List<Int>, label: String, batchMs: Int, lossPct: Int, repeatOnLoss: Boolean) {
        for (sl in slots) {
            if (clips[sl].isEmpty()) {
                setStatus("nothing recorded in ${slotName(sl)} yet")
                return
            }
        }
        if (busy) {
            say("voice lab is busy")
            return
        }
        busy = true
        val data = slots.map { clips[it] }
        val seed = System.nanoTime() // one seed per press, so every clip loses the same packets
        setStatus("encoding...")
        Thread {
            try {
                val infos = ArrayList<String>()
                for ((n, sl) in slots.withIndex()) {
                    var codec: SpeechCodec? = null // a fresh codec each time, so neither clip inherits the other's state
                    try {
                        codec = makeCodec(label)
                        val r = process(data[n], codec, batchMs, lossPct, repeatOnLoss, seed)
                        setStatus("playing ${slotName(sl)}... ${r.info}")
                        playBlocking(r.samples)
                        infos.add(if (slots.size > 1) "${slotName(sl)}: ${r.info}" else r.info)
                        if (n < slots.size - 1) Thread.sleep(500)
                    } finally {
                        codec?.release()
                    }
                }
                finish(infos.joinToString("\n"))
            } catch (e: Throwable) {
                finish("error: ${e.javaClass.simpleName}: ${e.message}")
            }
        }.start()
    }

    // ------------------------------------------------------------ the simulated radio link

    private fun process(
        input: ShortArray,
        codec: SpeechCodec,
        batchMs: Int,
        lossPct: Int,
        repeatOnLoss: Boolean,
        seed: Long
    ): Result {
        val fs = codec.frameSamples
        val frameMs = fs / 8
        val perBatch = maxOf(1, batchMs / frameMs)
        val nFrames = (input.size + fs - 1) / fs
        val padded = input.copyOf(nFrames * fs)

        val frames = ArrayList<ByteArray>(nFrames)
        for (f in 0 until nFrames) frames.add(codec.encode(padded, f * fs))

        val out = ShortArray(nFrames * fs)
        val rnd = Random(seed)
        var packets = 0
        var lost = 0
        var payloadBytes = 0
        var lastGood: ShortArray? = null
        var f = 0
        while (f < nFrames) {
            val cnt = minOf(perBatch, nFrames - f)
            val packet = BitPack.pack(frames.subList(f, f + cnt), codec.bitsPerFrame)
            if (packet.size > payloadBytes) payloadBytes = packet.size
            packets++
            val audio = ShortArray(cnt * fs)
            if (rnd.nextInt(100) >= lossPct) {
                val rx = BitPack.unpack(packet, cnt, codec.bitsPerFrame)
                for (k in 0 until cnt) {
                    val dec = codec.decode(rx[k])
                    System.arraycopy(dec, 0, audio, k * fs, fs)
                }
                lastGood = audio
            } else {
                lost++
                val prev = lastGood
                if (repeatOnLoss && prev != null) {
                    for (i in audio.indices) audio[i] = (prev[i % prev.size] / 2).toShort()
                }
            }
            System.arraycopy(audio, 0, out, f * fs, cnt * fs)
            f += cnt
        }

        val pct = if (packets > 0) lost * 100.0 / packets else 0.0
        val fits = if (payloadBytes <= 24) "fits" else "does NOT fit"
        val info = "${codec.name}: ${frameMs} ms frames, $perBatch per packet = ${perBatch * frameMs} ms, " +
            "$payloadBytes bytes per packet ($fits the 24-byte legacy audio budget), " +
            "lost $lost of $packets packets (${f1(pct)}%)"
        return Result(out.copyOf(input.size), info)
    }

    private companion object {
        const val FRAME = 320 // 40 ms at 8 kHz
    }
}
