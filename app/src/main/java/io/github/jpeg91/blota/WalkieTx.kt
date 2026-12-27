package io.github.jpeg91.blota

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.AdvertiseData
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler

/** Where the transmitter gets its 40 ms frames of 8 kHz mono audio: the microphone or an imported file. */
internal interface FrameSource {
    fun open(frameSamples: Int): Boolean

    /** Blocks until one full frame is ready (real time); false means the source has ended or failed. */
    fun readFrame(out: ShortArray): Boolean

    fun close()
}

/**
 * Reads 40 ms frames of 8 kHz mono audio, recording at 16 or 48 kHz and averaging down if needed.
 * Optional clean-up before the codec: the device's noise suppressor and automatic gain control (when
 * it has them) and a 120 Hz high-pass filter that removes rumble and handling noise.
 */
@SuppressLint("MissingPermission")
internal class MicReader(
    private val noiseSuppress: Boolean = false,
    private val autoGain: Boolean = false,
    private val highPass: Boolean = false,
    private val info: ((String) -> Unit)? = null
) : FrameSource {
    private var rec: AudioRecord? = null
    private var factor = 1
    private var raw = ShortArray(0)
    private var suppressor: NoiseSuppressor? = null
    private var gain: AutomaticGainControl? = null

    // 2nd-order Butterworth high-pass, 120 Hz at 8 kHz
    private var hb0 = 0.0
    private var hb1 = 0.0
    private var hb2 = 0.0
    private var ha1 = 0.0
    private var ha2 = 0.0
    private var hx1 = 0.0
    private var hx2 = 0.0
    private var hy1 = 0.0
    private var hy2 = 0.0

    private fun setupHighPass() {
        val w0 = 2 * Math.PI * 120.0 / 8000.0
        val alpha = Math.sin(w0) / (2 * 0.7071)
        val c = Math.cos(w0)
        val a0 = 1 + alpha
        hb0 = (1 + c) / 2 / a0
        hb1 = -(1 + c) / a0
        hb2 = hb0
        ha1 = -2 * c / a0
        ha2 = (1 - alpha) / a0
        hx1 = 0.0; hx2 = 0.0; hy1 = 0.0; hy2 = 0.0
    }

    private fun filter(x: Int): Int {
        val xd = x.toDouble()
        val y = hb0 * xd + hb1 * hx1 + hb2 * hx2 - ha1 * hy1 - ha2 * hy2
        hx2 = hx1; hx1 = xd
        hy2 = hy1; hy1 = y
        return y.toInt().coerceIn(-32768, 32767)
    }

    private fun attachEffects(r: AudioRecord) {
        val notes = ArrayList<String>()
        if (noiseSuppress) {
            try {
                if (NoiseSuppressor.isAvailable()) {
                    suppressor = NoiseSuppressor.create(r.audioSessionId)?.also { it.enabled = true }
                }
            } catch (e: Exception) {
                suppressor = null
            }
            notes.add("noise suppression " + if (suppressor?.enabled == true) "on" else "not available")
        }
        if (autoGain) {
            try {
                if (AutomaticGainControl.isAvailable()) {
                    gain = AutomaticGainControl.create(r.audioSessionId)?.also { it.enabled = true }
                }
            } catch (e: Exception) {
                gain = null
            }
            notes.add("auto gain " + if (gain?.enabled == true) "on" else "not available")
        }
        if (highPass) {
            setupHighPass()
            notes.add("high-pass on")
        }
        if (notes.isNotEmpty()) info?.invoke("mic: " + notes.joinToString(", "))
    }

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
            attachEffects(r)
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
            val v = sum / factor
            out[i] = (if (highPass) filter(v) else v).toShort()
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
        suppressor?.release()
        suppressor = null
        gain?.release()
        gain = null
    }
}

/**
 * Push-to-talk transmitter. A capture thread reads the audio source, encodes Codec 2 frames in the
 * chosen mode and packs as many as fit into each BLOTA packet (6, 4, 3 or 4 frames); each finished
 * packet is handed to the main thread, which starts or updates the advertisement. Audio capture is
 * the clock: one packet leaves every 240, 160, 120 or 80 ms, depending on the mode.
 * On release the last partial packet is padded with silence and sent with the end flag, then kept
 * on air briefly so receivers have a few chances to hear it. Every transmission carries a talker
 * tag, chosen by the caller, so receivers can tell simultaneous talkers apart.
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

    /** The talker tag (0-15) for the next transmission, read once when it starts. */
    @Volatile
    var talkerTag = 0

    /** The tag used by the current or latest transmission. */
    @Volatile
    var tagSent = 0
        private set

    /** Index into WalkieProtocol.MODES, read once when a transmission starts. */
    @Volatile
    var modeIndex = 0

    /** Parallel advertising sets carrying each packet (1-3), read when a transmission's first packet is sent. */
    @Volatile
    var parallelSets = 1

    /** With several sets: true = sets take turns carrying packets; false = every set carries each packet. */
    @Volatile
    var interleave = false

    /** Microphone clean-up, read once when a transmission starts. */
    @Volatile
    var micNoiseSuppress = false

    @Volatile
    var micAutoGain = false

    @Volatile
    var micHighPass = false

    var packetsSent = 0
        private set

    fun isTalking() = running

    fun start(channel: Int): Boolean = startWith(
        channel,
        MicReader(micNoiseSuppress, micAutoGain, micHighPass) { m -> handler.post { say(m) } }
    )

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
        val tag = talkerTag and 0x0F
        tagSent = tag
        val t = Thread { captureLoop(channel, mode, tag, src) }
        thread = t
        t.start()
        return true
    }

    /** Called when the button is released. */
    fun stop() {
        running = false
    }

    // ------------------------------------------------------------ capture thread

    private fun captureLoop(channel: Int, mode: Int, tag: Int, src: FrameSource) {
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
            val perPacket = (Blota.PAYLOAD_BYTES * 8) / c.bitsPerFrame
            val buf = ShortArray(fs)
            val silence = ShortArray(fs)
            val frames = ArrayList<ByteArray>()
            while (running) {
                if (!src.readFrame(buf)) break
                frames.add(c.encode(buf, 0))
                if (frames.size == perPacket) {
                    emit(frames, c.bitsPerFrame, channel, mode, tag, false)
                    frames.clear()
                }
            }
            while (frames.size < perPacket) frames.add(c.encode(silence, 0))
            emit(frames, c.bitsPerFrame, channel, mode, tag, true)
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

    private fun emit(frames: List<ByteArray>, bitsPerFrame: Int, channel: Int, mode: Int, tag: Int, eot: Boolean) {
        val audio = BitPack.pack(frames, bitsPerFrame)
        val s = seq
        seq = (seq + 1) and Blota.SEQ_MASK
        val packet = WalkieProtocol.build(channel, mode, eot, tag, s, audio)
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
                    say("parallel sets not supported on this device, using 1")
                    n = 1
                }
                val taking = n > 1 && interleave
                say("sending: ${WalkieProtocol.MODES[lastModeSent]}, talker $tagSent, $n set(s)" + if (taking) ", interleaved" else "")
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
