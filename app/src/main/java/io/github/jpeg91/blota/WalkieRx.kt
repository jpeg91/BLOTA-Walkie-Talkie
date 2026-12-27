
package io.github.jpeg91.blota

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin

/**
 * Listener. Scans for packets on the chosen channel, drops repeats by sequence number, decodes each
 * packet to 80-280 ms of audio (depending on the mode in its header) and feeds a playback thread through a queue.
 *
 *  - Missing packets (a gap in the sequence numbers) become silence, or a quieter repeat of the last
 *    packet, so speech timing stays natural.
 *  - The first packet of a transmission is held for [jitterMs] before playback starts.
 *  - A packet that arrives ahead of one that is still missing waits up to [holdMs] for it, so packets
 *    that come out of order (common when sets take turns) are played in order instead of being dropped.
 *  - A packet with the end-of-transmission flag ends the transmission with a short roger beep; if it
 *    is lost, silence for 1.5 s ends it instead.
 *  - Auto start delay: the delay before playback starts grows after a transmission that ran dry and
 *    shrinks slowly after clean ones.
 *  - Smooth timing: when little audio is buffered the next packet is slowed by a pitch period or two
 *    to rebuild the cushion; when a lot is buffered it is sped up (see [TimeStretch]).
 *  - The last transmission is kept in memory and can be played again with [replay].
 *  - Channel busy: [isReceiving] is true while someone is talking; [speakerActive] while our own speaker is
 *    playing (the hands-free mode must not hear that).
 *  - Signal strength: a smoothed reading ([signalDbm]) and a summary of each transmission's strength and loss.
 *  - Audio focus: other apps' audio is ducked or paused while a transmission plays (see [focusMode]).
 */
@SuppressLint("MissingPermission")
internal class WalkieRx(
    private val adapter: BluetoothAdapter,
    private val handler: Handler,
    private val say: (String) -> Unit,
    private val onState: (String) -> Unit
) {
    /** Roger beep amplitude (0..32767); set from the volume slider via WalkieCore. */
    @Volatile
    var beepLevel = 2000

    var currentChannel = 1

    @Volatile
    var jitterMs = 200

    @Volatile
    var fillWithPrevious = false

    /** True = the start delay adapts ([autoDelayMs]); false = the fixed [jitterMs] is used. */
    @Volatile
    var autoDelay = false

    /** Current adaptive start delay in ms (100-400). */
    @Volatile
    var autoDelayMs = 200
        private set

    /** Stretch or squeeze speech slightly to keep the playback cushion steady. */
    @Volatile
    var smoothTiming = false

    /** Playback ran dry (audio device starved) during the last transmission, and in total; API 24+ only. */
    @Volatile
    var lastUnderruns = 0
        private set

    @Volatile
    var totalUnderruns = 0
        private set

    /** Packets slowed down / sped up by smooth timing. */
    @Volatile
    var stretchedUp = 0
        private set

    @Volatile
    var stretchedDown = 0
        private set

    /** The last received transmission (8 kHz mono), for replay; null until one has been heard. */
    @Volatile
    private var lastTransmission: ShortArray? = null
    val replaySeconds: Double get() = (lastTransmission?.size ?: 0) / 8000.0
    val hasReplay: Boolean get() = lastTransmission != null

    @Volatile
    var isReplaying = false
        private set

    /** 0 = leave other audio alone, 1 = duck it while a transmission plays, 2 = pause it. */
    @Volatile
    var focusMode = 0

    /** Needed for audio focus; set by WalkieCore. */
    @Volatile
    var audioManager: AudioManager? = null

    /** Smoothed signal strength in dBm (0 = nothing heard yet) and when the last packet arrived. */
    @Volatile
    var signalDbm = 0
        private set

    @Volatile
    var lastRssiMs = 0L
        private set

    /** One line about the last heard transmission: packets, missed, signal strength. */
    @Volatile
    var lastTxSummary = ""
        private set

    /** True while someone is transmitting on our channel and we are receiving them. */
    val isReceiving: Boolean get() = active

    /** True while this device's speaker is playing (or about to play) received audio or a replay. */
    val speakerActive: Boolean get() = isReplaying || SystemClock.elapsedRealtime() < speakerUntilMs

    @Volatile
    private var speakerUntilMs = 0L
    @Volatile
    private var replayThread: Thread? = null

    /** How long a packet waits for an earlier missing one, in ms; 0 = no reordering. */
    @Volatile
    var holdMs = 100

    private class Chunk(val pcm: ShortArray, val kind: Int)

    private val startChunk = Chunk(ShortArray(0), KIND_START)
    private val endChunk = Chunk(ShortArray(0), KIND_END)
    private val queue = LinkedBlockingQueue<Chunk>()
    private val queuedSamples = AtomicInteger(0) // audio waiting in the queue, in samples

    private fun enqueue(c: Chunk) {
        queuedSamples.addAndGet(c.pcm.size)
        queue.offer(c)
    }

    private fun clearQueue() {
        queue.clear()
        queuedSamples.set(0)
    }

    /** While true (we are transmitting), incoming packets are ignored. */
    @Volatile
    var muted = false
        set(value) {
            field = value
            if (value) {
                stopReplay()
                clearQueue()
                abandonFocusNow()
                active = false
                currentTalker = -1
                held.clear()
                handler.removeCallbacks(flushRunnable)
            }
        }

    var received = 0
        private set
    var lostEstimate = 0
        private set
    var repeats = 0
        private set

    /** Times a late packet turned up in time and the packets waiting behind it played in order. */
    var reordered = 0
        private set

    /** Packets that arrived after we had already played on without them. */
    var tooLate = 0
        private set
    var lastRssi = 0
        private set

    // signal statistics of the transmission being received (main thread only)
    private var txRssiSum = 0L
    private var txRssiN = 0
    private var txRssiMin = 0
    private var txRssiMax = 0
    private var txRecv0 = 0
    private var txLost0 = 0

    private fun addTxRssi(v: Int) {
        txRssiSum += v
        txRssiN++
        if (txRssiN == 1 || v < txRssiMin) txRssiMin = v
        if (txRssiN == 1 || v > txRssiMax) txRssiMax = v
    }

    private fun noteRssi(v: Int, now: Long) {
        val fresh = lastRssiMs == 0L || now - lastRssiMs > 3000 || signalDbm == 0
        signalDbm = if (fresh) v else Math.round(signalDbm * 0.7 + v * 0.3).toInt()
        lastRssiMs = now
        lastRssi = v
    }

    private val codecs = HashMap<Int, Codec2Codec>() // one decoder per mode, made when first needed
    private var scanning = false

    /** Index into WalkieProtocol.MODES of the last packet received. */
    var lastMode = 0
        private set

    @Volatile
    private var playing = false
    private var playThread: Thread? = null

    // how many playback threads are alive; it should only ever be 0 or 1 (shown in the stats as a check)
    private val liveThreads = java.util.concurrent.atomic.AtomicInteger(0)
    val playbackThreads: Int get() = liveThreads.get()

    // transmission state, main thread only
    private class Held(val d: ByteArray, val h: Blota.Header, val arrivedMs: Long)

    private val held = HashMap<Int, Held>() // early packets waiting for a missing earlier one, by seq
    private val seen = BooleanArray(Blota.SEQ_SIZE) // sequence numbers played in the last 32 positions
    private val flushRunnable = Runnable { flushHeld() }
    @Volatile
    private var active = false
    private var lastSeq = 0
    private var lastPacketMs = 0L
    private var lastPcm: ShortArray? = null
    private var endedTag = -1 // the talker of the transmission that just ended; its late packets are ignored
    private var endedMs = 0L

    // who is talking: the tag of the talker being followed, and what we know about others on the channel
    @Volatile
    var currentTalker = -1
        private set

    /** The tag of the last talker we followed (stays after they finish). */
    var lastTalker = -1
        private set

    /** Packets ignored because someone else was already being followed. */
    var otherTalkerPackets = 0
        private set
    private var otherTag = -1
    private var otherTagMs = 0L

    /** The tag of a second talker heard in the last two seconds, or -1. */
    val otherTalker: Int
        get() = if (otherTag >= 0 && SystemClock.elapsedRealtime() - otherTagMs < 2000) otherTag else -1

    // when each talker tag was last heard on this channel (0 = never), so a new talker can avoid them
    private val tagHeardMs = LongArray(Blota.TAG_COUNT)

    fun tagLastHeard(tag: Int): Long = tagHeardMs[tag and 0x0F]

    val isListening get() = scanning

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = handle(result)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach { handle(it) }
        override fun onScanFailed(errorCode: Int) = say("scan failed: code $errorCode")
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (!scanning) return
            if (active && SystemClock.elapsedRealtime() - lastPacketMs > 1500) {
                enqueue(endChunk)
                finish(lastSeq)
            }
            handler.postDelayed(this, 300)
        }
    }

    // ------------------------------------------------------------ control

    fun start(): Boolean {
        if (scanning) return true
        if (adapter.bluetoothLeScanner == null) {
            say("no scanner available (Bluetooth off?)")
            return false
        }
        try {
            codecFor(0)
        } catch (e: Throwable) {
            say("Codec 2 unavailable: ${e.message}")
            return false
        }
        startScan()
        startPlayback()
        handler.postDelayed(watchdog, 300)
        onState("listening on channel $currentChannel")
        return true
    }

    fun stop() {
        handler.removeCallbacks(watchdog)
        if (scanning) {
            try {
                adapter.bluetoothLeScanner?.stopScan(scanCb)
            } catch (e: Exception) {
                say("scan stop error: ${e.message}")
            }
            scanning = false
        }
        playing = false
        playThread?.interrupt()
        playThread = null
        stopReplay()
        clearQueue()
        active = false
        currentTalker = -1
        held.clear()
        handler.removeCallbacks(flushRunnable)
        abandonFocusNow()
        codecs.values.forEach { it.release() }
        codecs.clear()
        onState("not listening")
    }

    fun setChannel(ch: Int) {
        currentChannel = ch
        if (scanning) {
            try {
                adapter.bluetoothLeScanner?.stopScan(scanCb)
            } catch (e: Exception) {
                say("scan stop error: ${e.message}")
            }
            startScan()
        }
        clearQueue()
        active = false
        currentTalker = -1
        otherTag = -1
        tagHeardMs.fill(0L) // talkers on another channel are different people
        held.clear()
        handler.removeCallbacks(flushRunnable)
        onState("listening on channel $currentChannel")
    }

    private fun startScan() {
        val scanner = adapter.bluetoothLeScanner ?: return
        // the chip passes up only this channel, this BLOTA version and voice types; talker, sequence and end flag are ignored
        val filter = WalkieProtocol.scanFilter(currentChannel)
        val sb = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
        if (Build.VERSION.SDK_INT >= 23) {
            sb.setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            sb.setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
        }
        if (Build.VERSION.SDK_INT >= 26) {
            sb.setLegacy(false)
            sb.setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
        }
        scanner.startScan(listOf(filter), sb.build(), scanCb)
        scanning = true
    }

    // ------------------------------------------------------------ packets

    private fun handle(r: ScanResult) {
        if (muted) return
        val d = r.scanRecord?.getManufacturerSpecificData(MFR_ID) ?: return
        if (d.size < Blota.PACKET_BYTES) return
        val h = Blota.parse(d) ?: return // too short, or another BLOTA version
        if (h.channel != currentChannel) return
        if (WalkieProtocol.modeOfType(h.type) < 0) return // not a voice packet
        val now = SystemClock.elapsedRealtime()
        noteRssi(r.rssi, now)
        tagHeardMs[h.tag] = now

        // follow one talker at a time, like a radio: anyone else who talks at the same time is ignored
        if (active && h.tag != currentTalker) {
            if (now - lastPacketMs > TAKEOVER_MS) {
                // the talker we were following has gone quiet (their last packet may have been lost): let this one in
                enqueue(endChunk)
                finish(lastSeq)
            } else {
                otherTalkerPackets++
                otherTag = h.tag
                otherTagMs = now
                return
            }
        }
        // late packets of the transmission that has just ended must not start a new one
        if (!active && h.tag == endedTag && now - endedMs < IGNORE_AFTER_END_MS) return
        if (active) addTxRssi(r.rssi)

        if (holdMs <= 0 || !active) {
            process(d, h, now) // no reordering, or the first packet of a transmission
            return
        }
        val seq = h.seq
        val ahead = (seq - (lastSeq + 1)) and Blota.SEQ_MASK // 0 = exactly the packet we are waiting for
        when {
            ahead == 0 -> {
                if (held.isNotEmpty()) reordered++ // the missing packet turned up; the ones behind it can play
                process(d, h, now)
                drainConsecutive(now)
                scheduleFlush(now)
            }
            ahead < Blota.SEQ_HALF -> { // ahead of a missing packet: wait for it
                if (held.containsKey(seq)) {
                    repeats++
                } else {
                    held[seq] = Held(d, h, now)
                    scheduleFlush(now)
                }
            }
            else -> noteOld(seq)
        }
    }

    /** Plays packets that were waiting, as long as each is the one that comes next. */
    private fun drainConsecutive(now: Long) {
        while (active) {
            val next = (lastSeq + 1) and Blota.SEQ_MASK
            val h = held.remove(next) ?: break
            process(h.d, h.h, now)
        }
    }

    private fun scheduleFlush(now: Long) {
        handler.removeCallbacks(flushRunnable)
        if (held.isEmpty()) return
        val oldest = held.values.minOf { it.arrivedMs }
        handler.postDelayed(flushRunnable, maxOf(1L, holdMs - (now - oldest)))
    }

    /** The wait is over: give up on the missing packet(s) and play on from the earliest packet we hold. */
    private fun flushHeld() {
        val now = SystemClock.elapsedRealtime()
        while (active && held.isNotEmpty()) {
            val oldest = held.values.minOf { it.arrivedMs }
            if (now - oldest < holdMs) break
            val base = (lastSeq + 1) and Blota.SEQ_MASK
            val seq = held.keys.minByOrNull { (it - base) and Blota.SEQ_MASK } ?: break
            val h = held.remove(seq) ?: break
            process(h.d, h.h, now) // fills the gap in front of it
            drainConsecutive(now)
        }
        scheduleFlush(now)
    }

    /** A packet behind the one we are up to: either a repeat, or one we already played on without. */
    private fun noteOld(seq: Int) {
        if (seen[seq]) repeats++ else tooLate++
    }

    private fun process(d: ByteArray, h: Blota.Header, now: Long) {
        val seq = h.seq
        val eot = h.end
        val mode = WalkieProtocol.modeOfType(h.type)

        var missing = 0
        if (active) {
            val diff = (seq - lastSeq) and Blota.SEQ_MASK
            if (diff == 0 || diff >= Blota.SEQ_HALF) { // repeat of a packet we already have, or an old one
                noteOld(seq)
                return
            }
            missing = diff - 1
        } else {
            clearQueue()
            enqueue(startChunk)
            txRssiSum = 0
            txRssiN = 0
            addTxRssi(lastRssi)
            txRecv0 = received
            txLost0 = lostEstimate
            lastPcm = null
            held.clear()
            java.util.Arrays.fill(seen, false)
        }

        if (missing > 0) {
            lostEstimate += missing
            repeat(minOf(missing, 3)) { enqueue(Chunk(gapFill(), KIND_FILL)) }
        }

        val pcm = decode(d, mode) ?: return
        lastMode = mode
        enqueue(Chunk(pcm, KIND_SPEECH))
        lastPcm = pcm
        received++
        lastSeq = seq
        seen[seq] = true
        seen[(seq + Blota.SEQ_HALF) and Blota.SEQ_MASK] = false
        lastPacketMs = now
        if (!active) {
            active = true
            currentTalker = h.tag
            lastTalker = h.tag
            onState("receiving on channel $currentChannel, talker ${h.tag}")
        }
        if (eot) {
            enqueue(Chunk(rogerBeep(), KIND_BEEP))
            enqueue(endChunk)
            finish(seq)
        }
    }

    private fun finish(seq: Int) {
        active = false
        endedTag = currentTalker
        currentTalker = -1
        held.clear()
        handler.removeCallbacks(flushRunnable)
        endedMs = SystemClock.elapsedRealtime()
        val got = received - txRecv0
        val missed = lostEstimate - txLost0
        val pct = if (got + missed > 0) missed * 100 / (got + missed) else 0
        val sig = if (txRssiN > 0) {
            ", signal avg ${txRssiSum / txRssiN} ($txRssiMin..$txRssiMax) dBm"
        } else {
            ""
        }
        lastTxSummary = "talker $endedTag, $got packets, ~$missed missed ($pct%)$sig"
        say("radio: $lastTxSummary")
        onState("listening on channel $currentChannel")
    }

    private fun framesPerPacket(c: Codec2Codec) = (Blota.PAYLOAD_BYTES * 8) / c.bitsPerFrame

    private fun codecFor(mode: Int): Codec2Codec =
        codecs.getOrPut(mode) { Codec2Codec(WalkieProtocol.MODES[mode]) }

    private fun decode(d: ByteArray, mode: Int): ShortArray? {
        val c = try {
            codecFor(mode)
        } catch (e: Throwable) {
            return null
        }
        val per = framesPerPacket(c)
        val audio = d.copyOfRange(Blota.HEADER_BYTES, Blota.HEADER_BYTES + Blota.PAYLOAD_BYTES)
        val frames = BitPack.unpack(audio, per, c.bitsPerFrame)
        val out = ShortArray(per * c.frameSamples)
        for (i in 0 until per) {
            val dec = c.decode(frames[i])
            System.arraycopy(dec, 0, out, i * c.frameSamples, c.frameSamples)
        }
        return out
    }

    private fun gapFill(): ShortArray {
        val prev = lastPcm
        if (fillWithPrevious && prev != null) {
            return ShortArray(prev.size) { (prev[it] / 2).toShort() }
        }
        return ShortArray(prev?.size ?: WalkieProtocol.DEFAULT_PACKET_SAMPLES) // silence the length of the last packet
    }

    /** Plays one roger beep right now (for the volume slider), whether or not we are listening. */
    fun previewBeep() {
        val pcm = rogerBeep()
        Thread {
            try {
                val min = AudioTrack.getMinBufferSize(
                    8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                @Suppress("DEPRECATION")
                val t = AudioTrack(
                    AudioManager.STREAM_MUSIC, 8000,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(min, pcm.size * 2), AudioTrack.MODE_STATIC
                )
                t.write(pcm, 0, pcm.size)
                t.play()
                Thread.sleep(300)
                t.release()
            } catch (e: Exception) {
                // ignore: preview only
            }
        }.start()
    }

    private fun rogerBeep(): ShortArray {
        val out = ShortArray(8 * 140) // 140 ms
        for (i in out.indices) {
            val f = if (i < 8 * 70) 1400.0 else 1000.0
            val fade = minOf(1.0, minOf(i, out.size - i) / 40.0)
            out[i] = (sin(2 * PI * f * i / 8000.0) * beepLevel * fade).toInt().toShort()
        }
        return out
    }

    // ------------------------------------------------------------ playback

    private fun underruns(t: AudioTrack): Int = if (Build.VERSION.SDK_INT >= 24) t.underrunCount else -1

    /** Audio the device still has to play: what is in the track's buffer plus what is queued, in ms. */
    private fun cushionMs(t: AudioTrack, written: Long): Long {
        val head = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
        val inTrack = (written - head).coerceAtLeast(0)
        return (inTrack + queuedSamples.get().coerceAtLeast(0)) / 8
    }

    // recording of the transmission being played, for replay (playback thread only)
    private var recBuf = ShortArray(8000 * 10)
    private var recLen = 0

    private fun record(p: ShortArray) {
        if (recLen + p.size > MAX_REPLAY_SAMPLES) return
        if (recLen + p.size > recBuf.size) recBuf = recBuf.copyOf(maxOf(recBuf.size * 2, recLen + p.size))
        System.arraycopy(p, 0, recBuf, recLen, p.size)
        recLen += p.size
    }

    private fun startPlayback() {
        playing = true
        val t = Thread {
            val minBuf = AudioTrack.getMinBufferSize(
                8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            @Suppress("DEPRECATION")
            val track = AudioTrack(
                AudioManager.STREAM_MUSIC, 8000,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, 16000), AudioTrack.MODE_STREAM
            )
            var written = 0L // samples written to the track
            var baseUnderruns = -1
            var speechInTx = 0
            var delayUsed = 0
            liveThreads.incrementAndGet()
            try {
                track.play()
                // a newer playback thread replaces this one, so two can never share the queue
                while (playing && playThread === Thread.currentThread()) {
                    val chunk = queue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                    queuedSamples.addAndGet(-chunk.pcm.size)
                    when (chunk.kind) {
                        KIND_START -> {
                            stopReplay()
                            requestFocus()
                            delayUsed = if (autoDelay) autoDelayMs else jitterMs
                            Thread.sleep(delayUsed.toLong()) // let the next packet arrive before we start
                            baseUnderruns = underruns(track)
                            speechInTx = 0
                            recLen = 0
                        }
                        KIND_END -> {
                            val under = if (baseUnderruns >= 0) underruns(track) - baseUnderruns else -1
                            endOfTransmission(under, speechInTx, delayUsed)
                            scheduleFocusRelease(cushionMs(track, written) + 400)
                            baseUnderruns = -1
                            speechInTx = 0
                        }
                        else -> {
                            var pcm = chunk.pcm
                            if (chunk.kind != KIND_BEEP) record(pcm)
                            if (chunk.kind == KIND_SPEECH) {
                                speechInTx++
                                if (smoothTiming && speechInTx > 1) pcm = smooth(pcm, cushionMs(track, written), delayUsed)
                            }
                            var off = 0
                            while (off < pcm.size && playing) {
                                val n = track.write(pcm, off, pcm.size - off)
                                if (n <= 0) break
                                off += n
                                written += n
                            }
                            speakerUntilMs = SystemClock.elapsedRealtime() + cushionMs(track, written) + 400
                        }
                    }
                }
            } catch (e: InterruptedException) {
                // stop() interrupts the thread
            } catch (e: Exception) {
                handler.post { say("playback error: ${e.javaClass.simpleName}: ${e.message}") }
            } finally {
                try {
                    track.stop()
                } catch (e: Exception) {
                    // ignore
                }
                track.release()
                liveThreads.decrementAndGet()
            }
        }
        playThread = t
        t.start()
    }

    /**
     * Keeps the playback cushion near the start delay: a packet that arrives when little is buffered
     * is stretched (slows speech by a few percent, so the next packet has longer to arrive); one that
     * arrives when a lot is buffered is squeezed.
     */
    private fun smooth(pcm: ShortArray, cushion: Long, target: Int): ShortArray {
        return when {
            target > 0 && cushion < target / 2 -> {
                stretchedUp++
                TimeStretch.stretch(pcm, if (cushion < target / 4) 2 else 1, true)
            }
            cushion > target + 350 -> {
                stretchedDown++
                TimeStretch.stretch(pcm, if (cushion > target + 700) 2 else 1, false)
            }
            else -> pcm
        }
    }

    /** Playback thread: a transmission has finished playing out. */
    private fun endOfTransmission(under: Int, speech: Int, delayUsed: Int) {
        if (speech == 0) return
        lastUnderruns = under
        totalUnderruns += maxOf(0, under)
        if (autoDelay && under >= 0 && delayUsed > 0) {
            if (under > 0) {
                autoDelayMs = minOf(AUTO_MAX_MS, autoDelayMs + 60)
            } else if (speech >= 4) {
                autoDelayMs = maxOf(AUTO_MIN_MS, autoDelayMs - 10)
            }
        }
        if (recLen >= 4000) lastTransmission = recBuf.copyOf(recLen) // at least half a second
        val msg = "heard $speech packets, start delay $delayUsed ms, " +
            (if (under >= 0) "$under underruns" else "underruns not measurable") +
            if (autoDelay) ", next delay $autoDelayMs ms" else ""
        handler.post { say(msg) }
    }

    // ------------------------------------------------------------ audio focus

    private var focusRequest: AudioFocusRequest? = null
    private var focusHeld = false
    private val focusListener = AudioManager.OnAudioFocusChangeListener { }
    private val releaseFocusRunnable = Runnable { abandonFocusNow() }

    @Synchronized
    private fun requestFocus() {
        handler.removeCallbacks(releaseFocusRunnable)
        val am = audioManager ?: return
        val mode = focusMode
        if (mode == 0 || focusHeld) return
        val gain = if (mode == 2) {
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
        } else {
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        }
        try {
            val result = if (Build.VERSION.SDK_INT >= 26) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(gain)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(focusListener)
                    .build()
                focusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, gain)
            }
            focusHeld = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } catch (e: Exception) {
            focusHeld = false
        }
    }

    @Synchronized
    private fun abandonFocusNow() {
        handler.removeCallbacks(releaseFocusRunnable)
        if (!focusHeld) return
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(focusListener)
            }
        } catch (e: Exception) {
            // ignore
        }
        focusRequest = null
        focusHeld = false
    }

    /** Gives focus back once the audio has finished playing. */
    private fun scheduleFocusRelease(afterMs: Long) {
        handler.removeCallbacks(releaseFocusRunnable)
        handler.postDelayed(releaseFocusRunnable, afterMs)
    }

    // ------------------------------------------------------------ replay

    /** Plays the last received transmission again. Returns false if there is none or we are busy. */
    fun replay(): Boolean {
        val pcm = lastTransmission ?: return false
        if (active || muted) return false
        stopReplay()
        isReplaying = true
        val t = Thread {
            var track: AudioTrack? = null
            try {
                val minBuf = AudioTrack.getMinBufferSize(
                    8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                @Suppress("DEPRECATION")
                val tr = AudioTrack(
                    AudioManager.STREAM_MUSIC, 8000,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf, 16000), AudioTrack.MODE_STREAM
                )
                track = tr
                tr.play()
                var off = 0
                while (off < pcm.size && replayThread === Thread.currentThread()) {
                    val n = tr.write(pcm, off, minOf(800, pcm.size - off))
                    if (n <= 0) break
                    off += n
                }
                // wait for the buffered audio to finish
                while (replayThread === Thread.currentThread() && (tr.playbackHeadPosition.toLong() and 0xFFFFFFFFL) < pcm.size) {
                    Thread.sleep(50)
                }
            } catch (e: InterruptedException) {
                // stopReplay() interrupts the thread
            } catch (e: Exception) {
                handler.post { say("replay error: ${e.javaClass.simpleName}: ${e.message}") }
            } finally {
                try {
                    track?.pause()
                    track?.flush()
                } catch (e: Exception) {
                    // ignore
                }
                track?.release()
                if (replayThread === Thread.currentThread()) {
                    isReplaying = false
                    replayThread = null
                }
            }
        }
        replayThread = t
        t.start()
        return true
    }

    fun stopReplay() {
        isReplaying = false
        replayThread?.interrupt()
        replayThread = null
    }

    private companion object {
        const val KIND_START = 0
        const val KIND_END = 1
        const val KIND_SPEECH = 2
        const val KIND_FILL = 3
        const val KIND_BEEP = 4
        const val TAKEOVER_MS = 600L // a new talker may take over once the one we follow has been quiet this long
        const val IGNORE_AFTER_END_MS = 2000L // late packets of a talker who has just finished are ignored this long
        const val AUTO_MIN_MS = 100
        const val AUTO_MAX_MS = 400
        const val MAX_REPLAY_SAMPLES = 8000 * 120 // two minutes
    }
}
