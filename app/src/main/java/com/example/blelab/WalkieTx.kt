package com.example.blelab

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.AdvertiseData
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler

/** Reads 40 ms frames of 8 kHz mono audio, recording at 16 or 48 kHz and averaging down if needed. */
@SuppressLint("MissingPermission")
internal class MicReader {
    private var rec: AudioRecord? = null
    private var factor = 1
    private var raw = ShortArray(0)

    fun open(frameSamples: Int): Boolean {
        for (rate in intArrayOf(8000, 16000, 48000)) {
            val minBuf = AudioRecord.getMinBufferSize(
                rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) continue
            val r = AudioRecord(
                MediaRecorder.AudioSource.MIC, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, rate / 2)
            )
            if (r.state != AudioRecord.STATE_INITIALIZED) {
                r.release()
                continue
            }
            factor = rate / 8000
            raw = ShortArray(frameSamples * factor)
            r.startRecording()
            rec = r
            return true
        }
        return false
    }

    /** Blocks until one full frame has been read. */
    fun readFrame(out: ShortArray): Boolean {
        val r = rec ?: return false
        var got = 0
        while (got < raw.size) {
            val n = r.read(raw, got, raw.size - got)
            if (n <= 0) return false
            got += n
        }
        for (i in out.indices) {
            var sum = 0
            for (k in 0 until factor) sum += raw[i * factor + k]
            out[i] = (sum / factor).toShort()
        }
        return true
    }

    fun close() {
        try {
            rec?.stop()
        } catch (e: Exception) {
            // ignore: already stopped
        }
        rec?.release()
        rec = null
    }
}

/**
 * Push-to-talk transmitter. A capture thread reads the microphone, encodes Codec 2 700C frames and
 * packs 7 of them per packet; each finished packet is handed to the main thread, which starts or
 * updates the advertisement. Audio capture is the clock: one packet leaves every 280 ms.
 * On release the last partial packet is padded with silence and sent with the end-of-transmission
 * flag, then kept on air briefly so receivers have a few chances to hear it.
 */
@SuppressLint("MissingPermission")
internal class WalkieTx(
    private val adapter: BluetoothAdapter,
    private val handler: Handler,
    private val say: (String) -> Unit,
    private val onIdle: () -> Unit
) {
    @Volatile
    private var running = false
    private var thread: Thread? = null
    private var tx: Tx? = null
    private var seq = 0
    private var stopToken = 0

    var packetsSent = 0
        private set

    fun isTalking() = running

    fun start(channel: Int): Boolean {
        if (running) return true
        if (adapter.bluetoothLeAdvertiser == null) {
            say("no advertiser available (Bluetooth off?)")
            return false
        }
        val old = thread
        if (old != null && old.isAlive) old.join(400)
        stopToken++ // cancels a pending tail stop, so a quick re-press keeps the advertisement running
        running = true
        val t = Thread { captureLoop(channel) }
        thread = t
        t.start()
        return true
    }

    /** Called when the button is released. */
    fun stop() {
        running = false
    }

    // ------------------------------------------------------------ capture thread

    private fun captureLoop(channel: Int) {
        var codec: Codec2Codec? = null
        val mic = MicReader()
        var eotSent = false
        try {
            val c = Codec2Codec(WalkieProtocol.MODE)
            codec = c
            val fs = c.frameSamples
            if (!mic.open(fs)) {
                handler.post { say("microphone unavailable") }
                return
            }
            val perPacket = (WalkieProtocol.AUDIO_BYTES * 8) / c.bitsPerFrame
            val buf = ShortArray(fs)
            val silence = ShortArray(fs)
            val frames = ArrayList<ByteArray>()
            while (running) {
                if (!mic.readFrame(buf)) break
                frames.add(c.encode(buf, 0))
                if (frames.size == perPacket) {
                    emit(frames, c.bitsPerFrame, channel, false)
                    frames.clear()
                }
            }
            while (frames.size < perPacket) frames.add(c.encode(silence, 0))
            emit(frames, c.bitsPerFrame, channel, true)
            eotSent = true
        } catch (e: Throwable) {
            handler.post { say("transmit error: ${e.javaClass.simpleName}: ${e.message}") }
        } finally {
            mic.close()
            codec?.release()
            running = false
            if (!eotSent) handler.post { onIdle() }
        }
    }

    private fun emit(frames: List<ByteArray>, bitsPerFrame: Int, channel: Int, eot: Boolean) {
        val audio = BitPack.pack(frames, bitsPerFrame)
        val s = seq
        seq = (seq + 1) and 0xFF
        val packet = WalkieProtocol.build(channel, eot, s, audio)
        handler.post { deliver(packet, eot) }
    }

    // ------------------------------------------------------------ main thread

    private fun deliver(payload: ByteArray, last: Boolean) {
        val advr = adapter.bluetoothLeAdvertiser
        if (advr == null) {
            say("advertiser went away")
            if (last) onIdle()
            return
        }
        val d = AdvertiseData.Builder()
            .addManufacturerData(MFR_ID, payload)
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .build()
        try {
            val cur = tx
            if (cur == null) {
                val nt: Tx = if (Build.VERSION.SDK_INT >= 26) SetTx(advr, true, false, say) else RestartTx(advr, say)
                tx = nt
                nt.start(d)
            } else {
                cur.update(d)
            }
            packetsSent++
        } catch (e: Exception) {
            say("advertising error: ${e.javaClass.simpleName}: ${e.message}")
            tx = null
        }
        if (last) {
            val token = stopToken
            handler.postDelayed({
                if (token == stopToken) {
                    try {
                        tx?.stop()
                    } catch (e: Exception) {
                        say("stop error: ${e.message}")
                    }
                    tx = null
                    onIdle()
                }
            }, 350)
        }
    }
}
