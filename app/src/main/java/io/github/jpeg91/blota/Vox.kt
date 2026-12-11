package io.github.jpeg91.blota

import android.os.Handler
import android.os.SystemClock
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * Audio for a hands-free (VOX) transmission: frames handed over by [VoxController], which owns the
 * microphone. Ends (so the transmitter sends its end-of-transmission packet) when [finish] is called.
 */
internal class VoxSource : FrameSource {
    private val q = LinkedBlockingQueue<ShortArray>()

    @Volatile
    var finished = false
        private set
    private var per = 2

    fun offer(f: ShortArray) {
        if (!finished) q.offer(f)
    }

    fun finish() {
        finished = true
    }

    override fun open(frameSamples: Int): Boolean {
        per = (frameSamples / VoxController.FRAME).coerceAtLeast(1)
        return true
    }

    /** Next 20 ms of audio, waiting for it; null once the source is finished and empty. */
    private fun next(): ShortArray? {
        while (true) {
            val x = q.poll(100, TimeUnit.MILLISECONDS)
            if (x != null) return x
            if (finished) return null
        }
    }

    override fun readFrame(out: ShortArray): Boolean {
        java.util.Arrays.fill(out, 0.toShort())
        var at = 0
        for (k in 0 until per) {
            // a part-filled last frame is still sent; the next call then ends the transmission
            val f = next() ?: return at > 0
            System.arraycopy(f, 0, out, at, minOf(f.size, out.size - at))
            at += VoxController.FRAME
        }
        return true
    }

    override fun close() {
        finished = true
    }
}

/**
 * Hands-free mode. Keeps the microphone open, learns the background noise level, and when the voice
 * is clearly louder than that for 60 ms it starts a transmission (including the 200 ms before the
 * trigger, so the first syllable is not lost). It ends the transmission after 1.2 s of quiet.
 * It never arms while we are receiving, while our speaker is playing or while we are transmitting,
 * so it cannot hear and re-send what comes out of its own speaker.
 */
internal class VoxController(
    private val handler: Handler,
    private val canArm: () -> Boolean,
    private val onTrigger: (VoxSource) -> Unit,
    private val say: (String) -> Unit
) {
    /** 0 = low (needs a loud voice), 1 = medium, 2 = high (picks up quiet speech). */
    @Volatile
    var sensitivity = 1

    @Volatile
    var noiseSuppress = false

    @Volatile
    var autoGain = false

    @Volatile
    var highPass = false

    @Volatile
    var level = 0
        private set

    @Volatile
    var threshold = 0
        private set

    @Volatile
    private var state = OFF

    @Volatile
    private var running = false
    private var thread: Thread? = null

    val isRunning: Boolean get() = running

    fun describe(): String = when (state) {
        CALIBRATING -> "listening to the background noise"
        ARMED -> "armed, level $level / trigger $threshold"
        TALKING -> "transmitting, level $level / trigger $threshold"
        PAUSED -> "paused (receiving, speaker playing or transmitting)"
        else -> "off"
    }

    fun start() {
        if (running) return
        thread?.join(400)
        running = true
        state = CALIBRATING
        val t = Thread { loop() }
        thread = t
        t.start()
    }

    /** Stops and releases the microphone (waits briefly so a transmission can take it over). */
    fun stop() {
        running = false
        thread?.join(400)
        thread = null
        state = OFF
    }

    private fun rms(f: ShortArray): Double {
        var e = 0.0
        for (v in f) e += v.toDouble() * v
        return sqrt(e / f.size)
    }

    private fun loop() {
        val mic = MicReader(noiseSuppress, autoGain, highPass) { m -> handler.post { say(m) } }
        if (!mic.open(FRAME)) {
            handler.post { say("VOX: microphone unavailable") }
            running = false
            state = OFF
            return
        }
        val frame = ShortArray(FRAME)
        val pre = java.util.ArrayDeque<ShortArray>()
        var noise = 150.0
        var over = 0
        var warmUp = 25 // 0.5 s to learn the background noise before arming
        var current: VoxSource? = null
        var lastLoud = 0L
        var startedAt = 0L
        var cooldownUntil = 0L
        try {
            while (running) {
                if (!mic.readFrame(frame)) break
                val f = frame.copyOf()
                val lv = rms(f)
                level = lv.toInt()
                val factor: Double
                val floor: Double
                when (sensitivity) {
                    0 -> { factor = 5.0; floor = 700.0 }
                    2 -> { factor = 2.5; floor = 250.0 }
                    else -> { factor = 3.5; floor = 400.0 }
                }
                val thr = maxOf(floor, noise * factor)
                threshold = thr.toInt()
                val now = SystemClock.elapsedRealtime()

                val cur = current
                if (cur != null) {
                    cur.offer(f)
                    if (lv > thr * 0.7) lastLoud = now
                    if (cur.finished || (now - lastLoud > HANG_MS && now - startedAt > MIN_MS)) {
                        cur.finish()
                        current = null
                        cooldownUntil = now + 800
                        over = 0
                        pre.clear()
                        state = PAUSED
                    } else {
                        state = TALKING
                    }
                    continue
                }

                pre.addLast(f)
                if (pre.size > PRE_FRAMES) pre.removeFirst()
                if (now < cooldownUntil || !canArm()) {
                    over = 0
                    state = PAUSED
                    continue
                }
                // the noise estimate falls quickly and rises slowly, and ignores anything above the trigger
                if (lv < noise) noise = noise * 0.5 + lv * 0.5 else if (lv < thr) noise += (lv - noise) * 0.02
                if (warmUp > 0) {
                    warmUp--
                    state = CALIBRATING
                    continue
                }
                state = ARMED
                if (lv > thr) over++ else over = 0
                if (over >= 3) {
                    val src = VoxSource()
                    for (p in pre) src.offer(p)
                    pre.clear()
                    current = src
                    lastLoud = now
                    startedAt = now
                    over = 0
                    state = TALKING
                    handler.post { onTrigger(src) }
                }
            }
        } catch (e: Throwable) {
            handler.post { say("VOX error: ${e.javaClass.simpleName}: ${e.message}") }
        } finally {
            current?.finish()
            mic.close()
            state = OFF
        }
    }

    companion object {
        const val FRAME = 160 // 20 ms at 8 kHz
        private const val PRE_FRAMES = 10
        private const val HANG_MS = 1200L
        private const val MIN_MS = 800L
        private const val OFF = 0
        private const val CALIBRATING = 1
        private const val ARMED = 2
        private const val TALKING = 3
        private const val PAUSED = 4
    }
}
