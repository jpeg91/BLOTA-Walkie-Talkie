package io.github.jpeg91.blota

import kotlin.math.sqrt

/**
 * Stretches or squeezes speech by whole pitch periods, without changing its pitch. The pitch period
 * is found by autocorrelation near the middle of the audio; one period is then added (or removed)
 * with a cross-fade, so there is no click. Each operation changes the length by 4-18 ms, which is
 * not noticeable on its own.
 */
internal object TimeStretch {
    private const val T_MIN = 28 // 285 Hz at 8 kHz
    private const val T_MAX = 140 // 57 Hz
    private const val WINDOW = 160 // 20 ms compared when looking for the period
    private const val MIN_SEGMENT = 320 // 40 ms; a shorter piece is left alone
    private const val FALLBACK_PERIOD = 80 // used when nothing looks like a voiced sound

    /** Adds ([expand] = true, slows speech) or removes whole pitch periods, [ops] times (1-2). */
    fun stretch(x: ShortArray, ops: Int, expand: Boolean): ShortArray {
        val n = ops.coerceIn(1, 2).coerceAtMost(x.size / MIN_SEGMENT)
        if (n < 1) return x
        val segLen = x.size / n
        val parts = ArrayList<ShortArray>(n)
        var total = 0
        for (i in 0 until n) {
            val from = i * segLen
            val to = if (i == n - 1) x.size else from + segLen
            val p = oneOp(x.copyOfRange(from, to), expand)
            parts.add(p)
            total += p.size
        }
        val out = ShortArray(total)
        var at = 0
        for (p in parts) {
            System.arraycopy(p, 0, out, at, p.size)
            at += p.size
        }
        return out
    }

    private fun oneOp(s: ShortArray, expand: Boolean): ShortArray {
        val n = s.size
        val m = n / 2
        val t = period(s, m)
        // blend: starts as the audio one period earlier, ends as the audio at m
        val blend = ShortArray(t) { i ->
            (((t - i) * s[m - t + i] + i * s[m + i]) / t).toShort()
        }
        return if (expand) {
            val out = ShortArray(n + t)
            System.arraycopy(s, 0, out, 0, m)
            System.arraycopy(blend, 0, out, m, t)
            System.arraycopy(s, m, out, m + t, n - m)
            out
        } else {
            val out = ShortArray(n - t)
            System.arraycopy(s, 0, out, 0, m - t)
            System.arraycopy(blend, 0, out, m - t, t)
            System.arraycopy(s, m + t, out, m, n - m - t)
            out
        }
    }

    /** Pitch period in samples: the lag at which the audio after [m] best matches the audio before it. */
    private fun period(s: ShortArray, m: Int): Int {
        val w = minOf(WINDOW, s.size - m)
        var ea = 0.0
        for (i in 0 until w) ea += s[m + i].toDouble() * s[m + i]
        if (ea < 1.0) return FALLBACK_PERIOD
        var best = -1.0
        var bestT = FALLBACK_PERIOD
        for (t in T_MIN..minOf(T_MAX, m)) {
            var eb = 0.0
            var c = 0.0
            for (i in 0 until w) {
                val b = s[m - t + i].toDouble()
                eb += b * b
                c += s[m + i] * b
            }
            if (eb < 1.0) continue
            val r = c / sqrt(ea * eb)
            if (r > best) {
                best = r
                bestT = t
            }
        }
        return if (best > 0.4) bestT else FALLBACK_PERIOD
    }
}
