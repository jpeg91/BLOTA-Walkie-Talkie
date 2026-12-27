package io.github.jpeg91.blota

import android.bluetooth.le.AdvertiseData
import android.os.Handler

/**
 * Several advertising sets that share the work: packet 0 goes on set 0, packet 1 on set 1, and so
 * on round the sets. Each set is then updated only every Nth packet, so it has time to put each
 * payload on the air (a set sends about every 100 ms), where one set updated every 80 ms often
 * overwrites a payload before it was ever sent. Unlike MultiTx, where every set carries the same
 * newest packet, a packet here is on the air on one set only, for N packet periods.
 *
 * The receiver drops repeats, puts packets that arrive out of order back in order within its reorder
 * hold, and drops anything older than the packet it has played up to (WalkieRx), so a payload that
 * is still on the air after the next one was heard is simply ignored.
 */
internal class InterleaveTx(
    private val handler: Handler,
    private val parts: List<Tx>,
    private val staggerMs: Long
) : Tx {
    private val n = parts.size
    private val own = arrayOfNulls<AdvertiseData>(n) // the packet each set will carry or carries
    private val started = BooleanArray(n)
    private var newestPacket: AdvertiseData? = null
    private var turn = 0
    private var gen = 0
    private var lateStartFailures = 0

    override fun start(d: AdvertiseData) {
        gen++
        val g = gen
        newestPacket = d
        own[0] = d
        turn = 1 % n
        parts[0].start(d)
        started[0] = true
        for (i in 1 until n) {
            handler.postDelayed({
                if (g == gen) {
                    // this set's own packet if it has one yet, otherwise the newest (a repeat is harmless)
                    val payload = own[i] ?: newestPacket
                    if (payload != null) {
                        try {
                            parts[i].start(payload)
                            started[i] = true
                        } catch (e: Exception) {
                            lateStartFailures++
                        }
                    }
                }
            }, staggerMs * i)
        }
    }

    override fun update(d: AdvertiseData) {
        newestPacket = d
        val i = turn
        turn = (turn + 1) % n
        own[i] = d
        if (started[i]) parts[i].update(d)
    }

    /**
     * The last packet of a transmission (it carries the end flag). It goes on the next set now and on
     * the others a moment later, so the packets they are still sending get a last chance to be heard.
     */
    fun updateFinal(d: AdvertiseData) {
        update(d)
        val g = gen
        val sent = (turn + n - 1) % n
        handler.postDelayed({
            if (g == gen) {
                for (i in 0 until n) {
                    if (i != sent) {
                        own[i] = d
                        if (started[i]) {
                            try {
                                parts[i].update(d)
                            } catch (e: Exception) {
                                lateStartFailures++
                            }
                        }
                    }
                }
            }
        }, 150)
    }

    override fun stop() {
        gen++
        for (i in parts.indices) {
            if (started[i]) {
                try {
                    parts[i].stop()
                } catch (e: Exception) {
                    lateStartFailures++
                }
                started[i] = false
            }
        }
    }

    override fun summary() = parts.joinToString(" | ") { it.summary() }

    override fun okCount() = parts.sumOf { it.okCount() }

    override fun failCount() = parts.sumOf { it.failCount() } + lateStartFailures
}
