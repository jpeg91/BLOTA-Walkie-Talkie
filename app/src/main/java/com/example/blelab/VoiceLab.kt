package com.example.blelab

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Handler
import java.util.Random

// Voice Lab: record a few seconds, push it through a codec in packet-sized batches, drop packets at a
// chosen rate, and play the result. Nothing here uses Bluetooth; it answers "what does this packet
// length and loss rate sound like?".

@Suppress("DEPRECATION")
@SuppressLint("MissingPermission")
internal class VoiceLab(
    private val handler: Handler,
    private val say: (String) -> Unit,
    private val status: (String) -> Unit
) {
    private var pcm = ShortArray(0)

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

    fun record(seconds: Int) {
        if (busy) {
            say("voice lab is busy")
            return
        }
        busy = true
        setStatus("recording $seconds s, speak now...")
        Thread {
            try {
                val captured = capture(seconds)
                if (captured != null) {
                    handler.post {
                        pcm = captured
                        busy = false
                        status("recorded $seconds s. Play it back, or run it through a codec.")
                    }
                } else {
                    finish("recording failed (microphone unavailable or sample rate unsupported)")
                }
            } catch (e: Exception) {
                finish("record error: ${e.javaClass.simpleName}: ${e.message}")
            }
        }.start()
    }

    /** Records at 8 kHz, or at 16 / 48 kHz and averages down if the phone refuses 8 kHz. */
    private fun capture(seconds: Int): ShortArray? {
        for (rate in intArrayOf(8000, 16000, 48000)) {
            val minBuf = AudioRecord.getMinBufferSize(
                rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) continue
            val rec = AudioRecord(
                MediaRecorder.AudioSource.MIC, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, rate)
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                continue
            }
            val total = rate * seconds
            val raw = ShortArray(total)
            var got = 0
            rec.startRecording()
            while (got < total) {
                val n = rec.read(raw, got, minOf(1024, total - got))
                if (n <= 0) break
                got += n
            }
            rec.stop()
            rec.release()
            if (got < total) return null
            val f = rate / 8000
            return ShortArray(seconds * 8000) { i ->
                var sum = 0
                for (k in 0 until f) sum += raw[i * f + k]
                (sum / f).toShort()
            }
        }
        return null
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

    fun playOriginal() {
        if (pcm.isEmpty()) {
            setStatus("nothing recorded yet")
            return
        }
        if (busy) {
            say("voice lab is busy")
            return
        }
        busy = true
        val data = pcm
        setStatus("playing original...")
        Thread {
            try {
                playBlocking(data)
                finish("played original")
            } catch (e: Exception) {
                finish("playback error: ${e.javaClass.simpleName}: ${e.message}")
            }
        }.start()
    }

    fun playProcessed(label: String, batchMs: Int, lossPct: Int, repeatOnLoss: Boolean) {
        if (pcm.isEmpty()) {
            setStatus("nothing recorded yet")
            return
        }
        if (busy) {
            say("voice lab is busy")
            return
        }
        busy = true
        val data = pcm
        setStatus("encoding...")
        Thread {
            var codec: SpeechCodec? = null
            try {
                codec = makeCodec(label)
                val r = process(data, codec, batchMs, lossPct, repeatOnLoss)
                setStatus("playing... ${r.info}")
                playBlocking(r.samples)
                finish(r.info)
            } catch (e: Throwable) {
                finish("error: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                codec?.release()
            }
        }.start()
    }

    // ------------------------------------------------------------ the simulated radio link

    private fun process(
        input: ShortArray,
        codec: SpeechCodec,
        batchMs: Int,
        lossPct: Int,
        repeatOnLoss: Boolean
    ): Result {
        val fs = codec.frameSamples
        val frameMs = fs / 8
        val perBatch = maxOf(1, batchMs / frameMs)
        val nFrames = (input.size + fs - 1) / fs
        val padded = input.copyOf(nFrames * fs)

        val frames = ArrayList<ByteArray>(nFrames)
        for (f in 0 until nFrames) frames.add(codec.encode(padded, f * fs))

        val out = ShortArray(nFrames * fs)
        val rnd = Random()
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
}
