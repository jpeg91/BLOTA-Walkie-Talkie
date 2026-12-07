package com.example.blelab

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.AdvertiseData
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler

/** Where the transmitter gets its 40 ms frames of 8 kHz mono audio: the microphone or an imported file. */
internal interface FrameSource {
    fun open(frameSamples: Int): Boolean

    /** Blocks until one full frame is ready (real time); false means the source has ended or failed. */
    fun readFrame(out: ShortArray): Boolean

    fun close()
}

/** Reads 40 ms frames of 8 kHz mono audio, recording at 16 or 48 kHz and averaging down if needed. */
@SuppressLint("MissingPermission")
internal class MicReader : FrameSource {
    private var rec: AudioRecord? = null
    private var factor = 1
    private var raw = ShortArray(0)

    override fun open(frameSamples: Int): Boolean {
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
    override fun readFrame(out: ShortArray): Boolean {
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

    override fun close() {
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
    private var lastModeSent = 0 // for the log line when a transmission starts

    /** Index into WalkieProtocol.MODES, read once when a transmission starts. */
    @Volatile
    var modeIndex = 0

    /** Parallel advertising sets carrying each packet (1-3), read when a transmission's first packet is sent. */
    @Volatile
    var parallelSets = 1

    /** With several sets: true = sets take turns carrying packets; false = every set carries each packet. */
    @Volatile
    var interleave = false

    var packetsSent = 0
        private set

    fun isTalking() = running

    fun start(channel: Int): Boolean = startWith(channel, MicReader())

    /** Starts transmitting from any frame source (microphone or file). */
    fun startWith(channel: Int, src: FrameSource): Boolean {
        if (running) return true
        if (adapter.bluetoothLeAdvertiser == null) {
            say("no advertiser available (Bluetooth off?)")
            return false
        }
        val old = thread
        if (old != null && old.isAlive) old.join(400)
        stopToken++ // cancels a pending tail stop, so a quick re-press keeps the advertisement running
        running = true
        val mode = modeIndex.coerceIn(0, WalkieProtocol.MODES.size - 1)
        lastModeSent = mode
        val t = Thread { captureLoop(channel, mode, src) }
        thread = t
        t.start()
        return true
    }

    /** Called when the button is released. */
    fun stop() {
        running = false
    }

    // ------------------------------------------------------------ capture thread

    private fun captureLoop(channel: Int, mode: Int, src: FrameSource) {
        var codec: Codec2Codec? = null
        var eotSent = false
        try {
            val c = Codec2Codec(WalkieProtocol.MODES[mode])
            codec = c
            val fs = c.frameSamples
            if (!src.open(fs)) {
                handler.post { say("audio source unavailable (microphone busy or file empty)") }
                return
            }
            val perPacket = (WalkieProtocol.AUDIO_BYTES * 8) / c.bitsPerFrame
            val buf = ShortArray(fs)
            val silence = ShortArray(fs)
            val frames = ArrayList<ByteArray>()
            while (running) {
                if (!src.readFrame(buf)) break
                frames.add(c.encode(buf, 0))
                if (frames.size == perPacket) {
                    emit(frames, c.bitsPerFrame, channel, mode, false)
                    frames.clear()
                }
            }
            while (frames.size < perPacket) frames.add(c.encode(silence, 0))
            emit(frames, c.bitsPerFrame, channel, mode, true)
            eotSent = true
        } catch (e: Throwable) {
            handler.post { say("transmit error: ${e.javaClass.simpleName}: ${e.message}") }
        } finally {
            src.close()
            codec?.release()
            running = false
            if (!eotSent) handler.post { onIdle() }
        }
    }

    private fun emit(frames: List<ByteArray>, bitsPerFrame: Int, channel: Int, mode: Int, eot: Boolean) {
        val audio = BitPack.pack(frames, bitsPerFrame)
        val s = seq
        seq = (seq + 1) and 0xFF
        val packet = WalkieProtocol.build(channel, mode, eot, s, audio)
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
                fun one(): Tx = if (Build.VERSION.SDK_INT >= 26) SetTx(advr, true, false, say) else RestartTx(advr, say)
                var n = parallelSets.coerceIn(1, 3)
                if (n > 1 && (Build.VERSION.SDK_INT < 26 || !adapter.isMultipleAdvertisementSupported)) {
                    say("parallel sets not supported on this phone, using 1")
                    n = 1
                }
                val taking = n > 1 && interleave
                say("sending: ${WalkieProtocol.MODES[lastModeSent]}, $n set(s)" + if (taking) ", interleaved" else "")
                // sets are started a fraction of the 100 ms interval apart so their transmissions interleave
                val nt: Tx = when {
                    n <= 1 -> one()
                    taking -> InterleaveTx(handler, List(n) { one() }, 100L / n)
                    else -> MultiTx(handler, List(n) { one() }, 100L / n)
                }
                tx = nt
                nt.start(d)
            } else if (last && cur is InterleaveTx) {
                cur.updateFinal(d)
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
