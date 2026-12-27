package io.github.jpeg91.blota

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.util.Random

// Big Test: an automatic test sequence. One device runs "Send", the other "Receive".
//
// Both devices run the same fixed schedule (BIG_STEPS). Every test packet carries the run id and
// the step number, so the receiver sorts packets into steps by itself and no clock sync is needed.
// When the schedule is finished the sender broadcasts its own results as a small chunked
// "report carousel", so the receiver can print one combined report for both devices.
// The carousel runs only after the measurements, so it never disturbs them.
//
// Packet layout (manufacturer data 0xFFFF): a BLOTA draft 2 header (3 bytes: channel 0, experimental
// type 48 for test packets or 49 for report chunks) followed by the test's own fields. The test keeps
// its own 8-bit sequence number, because one step sends more than the header's 64 packets:
//   test packet   : [0..2]=BLOTA header [3]=seq [4]=runId [5]=step [6]=schedule version, rest filler
//   report chunk  : [0..2]=BLOTA header [3]=seq [4]=runId [5]=chunk index [6]=chunk count, then data

internal const val BT_VERSION = 6
private const val BT_CHANNEL = 0
private const val TYPE_TEST = Blota.TYPE_EXPERIMENTAL_FIRST // 48
private const val TYPE_REPORT = Blota.TYPE_EXPERIMENTAL_FIRST + 1 // 49
private const val BT_HEADER = 7 // BLOTA header plus the test's seq, run id and two more bytes
private const val REPORT_SECONDS = 20
private const val STEP_SEC = 10 // numbers settle well before this; keep durationSec * 1000 / intervalMs under 256
private const val REPORT_INTERVAL_MS = 120L
private const val CHUNK_DATA = 20 // 27 bytes minus BT_HEADER

private const val ST_PENDING = 0
private const val ST_RAN = 1
private const val ST_SKIPPED = 2
private const val ST_REJECTED = 3
private const val ST_PROBE_REJECTED = 4
private const val ST_PROBE_ACCEPTED = 5
private const val ST_RAN_FALLBACK = 6

private class Step(
    val name: String,
    val mode: Int, // 0 = extended set, 1 = legacy set, 2 = legacy stop/start
    val intervalMs: Long,
    val payload: Int,
    val coded: Boolean,
    val durationSec: Int,
    val probe: Boolean = false,
    val sets: Int = 1, // parallel advertising sets
    val interleave: Boolean = false // false: every set carries the same payload; true: sets take turns
)

// Keep seq below 256 inside a step: durationSec * 1000 / intervalMs must stay under 256.
private val BIG_STEPS: List<Step> = listOf(
    Step("legacy set 200ms", 1, 200, 27, false, STEP_SEC),
    Step("legacy set 100ms", 1, 100, 27, false, STEP_SEC),
    Step("legacy set 240ms", 1, 240, 27, false, STEP_SEC),
    Step("legacy set 300ms", 1, 300, 27, false, STEP_SEC),
    Step("legacy set 400ms", 1, 400, 27, false, STEP_SEC),
    Step("legacy set 500ms", 1, 500, 27, false, STEP_SEC),
    Step("legacy restart 200ms", 2, 200, 27, false, STEP_SEC),
    Step("probe: 28 byte legacy payload (sender only)", 1, 200, 28, false, 0, true),
    Step("2 parallel legacy sets, 100ms", 1, 100, 27, false, STEP_SEC, sets = 2),
    Step("2 parallel legacy sets, 200ms", 1, 200, 27, false, STEP_SEC, sets = 2),
    Step("3 parallel legacy sets, 100ms", 1, 100, 27, false, STEP_SEC, sets = 3),
    Step("3 parallel legacy sets, 200ms", 1, 200, 27, false, STEP_SEC, sets = 3),
    // the packet rates of the walkie-talkie's 1200 (160 ms) and 2400 (80 ms) modes, with and without parallel sets
    Step("legacy set 160ms (walkie 1200 rate)", 1, 160, 27, false, STEP_SEC),
    Step("legacy set 80ms (walkie 2400 rate)", 1, 80, 27, false, STEP_SEC),
    Step("2 parallel legacy sets, 160ms", 1, 160, 27, false, STEP_SEC, sets = 2),
    Step("2 parallel legacy sets, 80ms", 1, 80, 27, false, STEP_SEC, sets = 2),
    Step("3 parallel legacy sets, 160ms", 1, 160, 27, false, STEP_SEC, sets = 3),
    Step("3 parallel legacy sets, 80ms", 1, 80, 27, false, STEP_SEC, sets = 3),
    // sets taking turns (each carries every Nth packet) at the walkie-talkie packet rates
    Step("2 interleaved legacy sets, 160ms", 1, 160, 27, false, STEP_SEC, sets = 2, interleave = true),
    Step("3 interleaved legacy sets, 160ms", 1, 160, 27, false, STEP_SEC, sets = 3, interleave = true),
    Step("2 interleaved legacy sets, 80ms", 1, 80, 27, false, STEP_SEC, sets = 2, interleave = true),
    Step("3 interleaved legacy sets, 80ms", 1, 80, 27, false, STEP_SEC, sets = 3, interleave = true),
    // 120 ms is the walkie-talkie 1600 rate
    Step("legacy set 120ms (walkie 1600 rate)", 1, 120, 27, false, STEP_SEC),
    Step("2 parallel legacy sets, 120ms", 1, 120, 27, false, STEP_SEC, sets = 2),
    Step("3 parallel legacy sets, 120ms", 1, 120, 27, false, STEP_SEC, sets = 3),
    Step("2 interleaved legacy sets, 120ms", 1, 120, 27, false, STEP_SEC, sets = 2, interleave = true),
    Step("3 interleaved legacy sets, 120ms", 1, 120, 27, false, STEP_SEC, sets = 3, interleave = true),
    Step("extended set 200ms 100B", 0, 200, 100, false, STEP_SEC),
    Step("extended coded PHY 200ms 100B", 0, 200, 100, true, STEP_SEC),
    Step("legacy set 200ms (repeat of first step)", 1, 200, 27, false, STEP_SEC)
)

private fun statusName(c: Int) = when (c) {
    ST_RAN -> "ran"
    ST_SKIPPED -> "skipped (unsupported on sender)"
    ST_REJECTED -> "start rejected"
    ST_PROBE_REJECTED -> "oversize payload correctly rejected"
    ST_PROBE_ACCEPTED -> "oversize payload ACCEPTED (unexpected)"
    ST_RAN_FALLBACK -> "ran as legacy restart (API below 26 fallback)"
    else -> "not run"
}

private fun capsText(c: Int, maxLen: Int): String =
    "multiAdv=${(c and 1) != 0} offloadFilter=${(c and 2) != 0} extAdv=${(c and 4) != 0} " +
        "2M=${(c and 8) != 0} coded=${(c and 16) != 0} periodic=${(c and 32) != 0} maxAdvData=$maxLen"

private fun w16(out: ByteArrayOutputStream, v: Int) {
    out.write(v and 0xFF)
    out.write((v shr 8) and 0xFF)
}

private fun ascii(s: String, max: Int): ByteArray {
    val b = s.filter { it.code in 32..126 }.take(max).toByteArray(Charsets.US_ASCII)
    return byteArrayOf(b.size.toByte()) + b
}

/** Reorder hold times tried in the report (ms); 0 means a late packet is simply dropped. */
private val HOLD_TRIALS = listOf(0, 100, 150, 200, 250)

/**
 * Replays the arrivals of one step through the same reorder hold as WalkieRx and returns how many packets
 * would have been played in order. A packet that is behind the one being played is dropped; one ahead of a
 * missing packet waits up to holdMs for it, then the receiver gives up on the missing one and plays on.
 */
private fun simulateHold(arr: List<Long>, holdMs: Int): Int {
    var played = 0
    var started = false
    var lastSeq = 0
    val held = HashMap<Int, Long>() // seq -> arrival ms

    fun release(seq: Int) {
        played++
        lastSeq = seq
    }

    fun drain() {
        while (true) {
            val next = (lastSeq + 1) and Blota.SEQ_MASK
            if (held.remove(next) == null) break
            release(next)
        }
    }

    fun flush(now: Long) {
        while (held.isNotEmpty()) {
            val oldest = held.values.minOrNull() ?: break
            if (oldest + holdMs > now) break
            val base = (lastSeq + 1) and Blota.SEQ_MASK
            val seq = held.keys.minByOrNull { (it - base) and Blota.SEQ_MASK } ?: break
            held.remove(seq)
            release(seq)
            drain()
        }
    }

    for (a in arr) {
        val t = a shr 8
        val seq = (a and Blota.SEQ_MASK.toLong()).toInt() // the walkie-talkie sees only the low 6 bits
        if (holdMs > 0) flush(t)
        if (!started) {
            started = true
            release(seq)
            continue
        }
        if (holdMs <= 0) {
            val diff = (seq - lastSeq) and Blota.SEQ_MASK
            if (diff != 0 && diff < Blota.SEQ_HALF) release(seq)
            continue
        }
        val ahead = (seq - (lastSeq + 1)) and Blota.SEQ_MASK
        when {
            ahead == 0 -> {
                release(seq)
                drain()
            }
            ahead < Blota.SEQ_HALF -> if (!held.containsKey(seq)) held[seq] = t
        }
    }
    if (holdMs > 0) flush(Long.MAX_VALUE / 2)
    return played
}

@SuppressLint("MissingPermission")
internal class BigTest(
    private val adapter: BluetoothAdapter,
    private val handler: Handler,
    private val say: (String) -> Unit,
    private val noteProvider: () -> String,
    private val hwFilterProvider: () -> Boolean
) {
    private class Res {
        var status = ST_PENDING
        var ticks = 0
        var ok = 0
        var fail = 0
        var late = 0L
        var detail = ""
    }

    private class StepRx {
        val seen = BooleanArray(256)
        var cb = 0
        var unique = 0
        var dup = 0
        var maxSeq = -1
        var prevNs = 0L
        var ivMin = Double.MAX_VALUE
        var ivMax = 0.0
        var ivSum = 0.0
        var ivN = 0
        var gaps = 0
        var rssiSum = 0L
        var rssiN = 0
        var rssiMin = 0
        var rssiMax = 0
        var legacy = "?"
        val arr = ArrayList<Long>() // every callback in arrival order: (arrival ms shl 8) or seq
    }

    private class SenderInfo(
        val model: String,
        val release: String,
        val sdk: Int,
        val caps: Int,
        val maxLen: Int,
        val note: String,
        val steps: List<IntArray> // each: status, ticks, ok, fail, lateMs
    )

    private var kind = 0 // 0 nothing yet, 1 send, 2 receive
    private var running = false
    private var gen = 0
    private var phase = ""

    // ---- sender state
    private var runId = 0
    private val res = Array(BIG_STEPS.size) { Res() }
    private var stepIdx = -1
    private var tx: Tx? = null
    private var seq = 0
    private var ticks = 0
    private var lateMax = 0L
    private var nextTickAt = 0L
    private var sentNote = ""
    private var chunksOut: List<ByteArray> = emptyList()
    private var reportIdx = 0
    private var reportEndAt = 0L

    // ---- receiver state
    private var scanStarted = false
    private var rxHw = true
    private var rxRun = -1
    private var rx = newRx()
    private var curStep = -1
    private var chunkCount = 0
    private val chunks = arrayOfNulls<ByteArray>(256)
    private var senderInfo: SenderInfo? = null
    private var versionMismatch = false

    private fun newRx() = Array(BIG_STEPS.size) { StepRx() }

    fun hasReport() = kind != 0

    // ================================================================ common

    fun stop() {
        gen++
        handler.removeCallbacks(tickRunnable)
        handler.removeCallbacks(endStepRunnable)
        handler.removeCallbacks(reportTick)
        try {
            tx?.stop()
        } catch (e: Exception) {
            say("big test stop error: ${e.message}")
        }
        tx = null
        if (scanStarted) {
            try {
                adapter.bluetoothLeScanner?.stopScan(scanCb)
            } catch (e: Exception) {
                say("big test scan stop error: ${e.message}")
            }
            scanStarted = false
        }
        if (running) phase = "stopped"
        running = false
    }

    private fun capsByte(): Int {
        var v = 0
        if (adapter.isMultipleAdvertisementSupported) v = v or 1
        if (adapter.isOffloadedFilteringSupported) v = v or 2
        if (Build.VERSION.SDK_INT >= 26) {
            if (adapter.isLeExtendedAdvertisingSupported) v = v or 4
            if (adapter.isLe2MPhySupported) v = v or 8
            if (adapter.isLeCodedPhySupported) v = v or 16
            if (adapter.isLePeriodicAdvertisingSupported) v = v or 32
        }
        return v
    }

    private fun myMaxLen() = if (Build.VERSION.SDK_INT >= 26) adapter.leMaximumAdvertisingDataLength else 31

    // ================================================================ sender

    fun startSend(): Boolean {
        if (adapter.bluetoothLeAdvertiser == null) {
            say("no advertiser available (Bluetooth off?)")
            return false
        }
        stop()
        kind = 1
        running = true
        runId = Random().nextInt(256)
        for (r in res) {
            r.status = ST_PENDING
            r.ticks = 0
            r.ok = 0
            r.fail = 0
            r.late = 0L
            r.detail = ""
        }
        stepIdx = -1
        sentNote = noteProvider()
        phase = "starting"
        say("BIG TEST send start, run $runId, ${BIG_STEPS.size} steps")
        val g = gen
        handler.post { if (g == gen && running) nextStep() }
        return true
    }

    private fun effectiveMode(st: Step) = if (st.mode == 1 && Build.VERSION.SDK_INT < 26) 2 else st.mode

    private fun supported(st: Step): Boolean {
        if (st.probe) return Build.VERSION.SDK_INT >= 26
        if (st.sets > 1 && !adapter.isMultipleAdvertisementSupported) return false
        if (st.mode == 0) {
            if (Build.VERSION.SDK_INT < 26) return false
            if (!adapter.isLeExtendedAdvertisingSupported) return false
            if (st.coded && !adapter.isLeCodedPhySupported) return false
        }
        return true
    }

    private fun makeTx(advr: BluetoothLeAdvertiser, st: Step): Tx {
        fun one(): Tx = when (effectiveMode(st)) {
            0 -> SetTx(advr, false, st.coded, say)
            1 -> SetTx(advr, true, false, say)
            else -> RestartTx(advr, say)
        }
        if (st.sets <= 1) return one()
        val parts = List(st.sets) { one() }
        return if (st.interleave) InterleaveTx(handler, parts, 100L / st.sets) else MultiTx(handler, parts, 100L / st.sets)
    }

    private fun buildTest(st: Step): AdvertiseData {
        val b = ByteArray(st.payload) { 0x55 }
        Blota.writeHeader(b, BT_CHANNEL, TYPE_TEST, 0, seq and Blota.SEQ_MASK, false)
        b[3] = seq.toByte()
        b[4] = runId.toByte()
        b[5] = stepIdx.toByte()
        b[6] = BT_VERSION.toByte()
        return AdvertiseData.Builder()
            .addManufacturerData(MFR_ID, b)
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .build()
    }

    private fun nextStep() {
        if (!running || kind != 1) return
        stepIdx++
        if (stepIdx >= BIG_STEPS.size) {
            startReportPhase()
            return
        }
        val g = gen
        val st = BIG_STEPS[stepIdx]
        val r = res[stepIdx]
        phase = "step ${stepIdx + 1}/${BIG_STEPS.size}: ${st.name}"
        if (!supported(st)) {
            r.status = ST_SKIPPED
            say("step $stepIdx skipped (unsupported)")
            handler.post { if (g == gen && running) nextStep() }
            return
        }
        val advr = adapter.bluetoothLeAdvertiser
        if (advr == null) {
            r.status = ST_REJECTED
            r.detail = "no advertiser"
            handler.post { if (g == gen && running) nextStep() }
            return
        }
        if (st.probe) {
            runProbe(advr, st, r)
            return
        }
        val t = makeTx(advr, st)
        tx = t
        seq = 0
        ticks = 0
        lateMax = 0L
        try {
            t.start(buildTest(st))
        } catch (e: Exception) {
            r.status = ST_REJECTED
            r.detail = "${e.javaClass.simpleName}: ${e.message}"
            say("step $stepIdx start rejected: ${r.detail}")
            tx = null
            handler.postDelayed({ if (g == gen && running) nextStep() }, 1000)
            return
        }
        nextTickAt = SystemClock.uptimeMillis() + st.intervalMs
        handler.postAtTime(tickRunnable, nextTickAt)
        handler.postDelayed(endStepRunnable, st.durationSec * 1000L)
    }

    private fun runProbe(advr: BluetoothLeAdvertiser, st: Step, r: Res) {
        val g = gen
        val t = SetTx(advr, true, false, say)
        seq = 0
        try {
            t.start(buildTest(st))
            r.status = ST_PROBE_ACCEPTED
            try {
                t.stop()
            } catch (e2: Exception) {
                say("probe stop error: ${e2.message}")
            }
        } catch (e: Exception) {
            r.status = ST_PROBE_REJECTED
            r.detail = "${e.javaClass.simpleName}: ${e.message}"
        }
        handler.postDelayed({ if (g == gen && running) nextStep() }, 1500)
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            val t = tx ?: return
            if (!running || kind != 1 || stepIdx !in BIG_STEPS.indices) return
            val st = BIG_STEPS[stepIdx]
            val late = SystemClock.uptimeMillis() - nextTickAt
            if (late > lateMax) lateMax = late
            seq = (seq + 1) and 0xFF
            ticks++
            try {
                t.update(buildTest(st))
            } catch (e: Exception) {
                res[stepIdx].detail = "ended early, update rejected: ${e.javaClass.simpleName}: ${e.message}"
                say("step $stepIdx ${res[stepIdx].detail}")
                endStep()
                return
            }
            nextTickAt += st.intervalMs
            handler.postAtTime(this, nextTickAt)
        }
    }

    private val endStepRunnable = Runnable { endStep() }

    private fun endStep() {
        handler.removeCallbacks(tickRunnable)
        handler.removeCallbacks(endStepRunnable)
        val t = tx ?: return
        val idx = stepIdx
        val g = gen
        try {
            t.stop()
        } catch (e: Exception) {
            say("step $idx stop error: ${e.message}")
        }
        handler.postDelayed({
            if (g == gen && running && kind == 1) {
                val r = res[idx]
                val st = BIG_STEPS[idx]
                r.status = if (effectiveMode(st) != st.mode) ST_RAN_FALLBACK else ST_RAN
                r.ticks = ticks
                r.ok = t.okCount()
                r.fail = t.failCount()
                r.late = lateMax
                tx = null
                handler.postDelayed({ if (g == gen && running) nextStep() }, 1500)
            }
        }, 500)
    }

    // ---- report carousel

    private fun buildSenderReport(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(BT_VERSION)
        out.write(ascii(Build.MODEL, 24))
        out.write(ascii(Build.VERSION.RELEASE, 8))
        out.write(Build.VERSION.SDK_INT and 0xFF)
        out.write(capsByte())
        w16(out, myMaxLen())
        out.write(ascii(sentNote, 24))
        out.write(BIG_STEPS.size)
        for (r in res) {
            out.write(r.status)
            w16(out, r.ticks)
            w16(out, r.ok)
            w16(out, r.fail)
            w16(out, minOf(r.late, 65535L).toInt())
        }
        return out.toByteArray()
    }

    private fun buildChunk(i: Int): AdvertiseData {
        val data = chunksOut[i]
        val b = ByteArray(BT_HEADER + data.size)
        Blota.writeHeader(b, BT_CHANNEL, TYPE_REPORT, 0, seq and Blota.SEQ_MASK, false)
        b[3] = seq.toByte()
        b[4] = runId.toByte()
        b[5] = i.toByte()
        b[6] = chunksOut.size.toByte()
        System.arraycopy(data, 0, b, BT_HEADER, data.size)
        return AdvertiseData.Builder()
            .addManufacturerData(MFR_ID, b)
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .build()
    }

    private fun startReportPhase() {
        val body = buildSenderReport()
        val n = (body.size + CHUNK_DATA - 1) / CHUNK_DATA
        chunksOut = (0 until n).map { i ->
            body.copyOfRange(i * CHUNK_DATA, minOf(body.size, (i + 1) * CHUNK_DATA))
        }
        val advr = adapter.bluetoothLeAdvertiser
        if (advr == null) {
            finishSend("no advertiser for report")
            return
        }
        val t: Tx = if (Build.VERSION.SDK_INT >= 26) SetTx(advr, true, false, say) else RestartTx(advr, say)
        tx = t
        reportIdx = 0
        seq = 0
        try {
            t.start(buildChunk(0))
        } catch (e: Exception) {
            say("report start rejected: ${e.message}")
            tx = null
            finishSend("report could not start")
            return
        }
        say("sending report: ${body.size} bytes in $n chunks for $REPORT_SECONDS s")
        reportEndAt = SystemClock.uptimeMillis() + REPORT_SECONDS * 1000L
        nextTickAt = SystemClock.uptimeMillis() + REPORT_INTERVAL_MS
        handler.postAtTime(reportTick, nextTickAt)
    }

    private val reportTick = object : Runnable {
        override fun run() {
            val t = tx ?: return
            if (!running || kind != 1) return
            val left = (reportEndAt - SystemClock.uptimeMillis()) / 1000
            if (left < 0) {
                finishSend("done")
                return
            }
            phase = "sending report to receiver, ${left}s left"
            reportIdx = (reportIdx + 1) % chunksOut.size
            seq = (seq + 1) and 0xFF
            try {
                t.update(buildChunk(reportIdx))
            } catch (e: Exception) {
                say("report update rejected: ${e.message}")
                finishSend("report failed")
                return
            }
            nextTickAt += REPORT_INTERVAL_MS
            handler.postAtTime(this, nextTickAt)
        }
    }

    private fun finishSend(msg: String) {
        handler.removeCallbacks(reportTick)
        try {
            tx?.stop()
        } catch (e: Exception) {
            say("finish stop error: ${e.message}")
        }
        tx = null
        running = false
        phase = "finished ($msg). Tap Copy big report to copy this device's results."
        say("BIG TEST send finished: $msg")
    }

    // ================================================================ receiver

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = handle(result)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach { handle(it) }
        override fun onScanFailed(errorCode: Int) = say("big test scan FAILED: code $errorCode")
    }

    fun startReceive(): Boolean {
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            say("no scanner available (Bluetooth off?)")
            return false
        }
        stop()
        kind = 2
        running = true
        rxHw = hwFilterProvider()
        rxRun = -1
        rx = newRx()
        curStep = -1
        chunks.fill(null)
        chunkCount = 0
        senderInfo = null
        versionMismatch = false
        val filters = ArrayList<ScanFilter>()
        if (rxHw) {
            filters.add(Blota.scanFilter(BT_CHANNEL, Blota.TYPE_EXPERIMENTAL_FIRST, 2))
        }
        val sb = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
        if (Build.VERSION.SDK_INT >= 23) {
            sb.setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            sb.setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
        }
        if (Build.VERSION.SDK_INT >= 26) {
            sb.setLegacy(false)
            sb.setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
        }
        scanner.startScan(filters, sb.build(), scanCb)
        scanStarted = true
        say("BIG TEST receive start (hw filter: $rxHw)")
        return true
    }

    private fun handle(r: ScanResult) {
        if (!running || kind != 2) return
        val d = r.scanRecord?.getManufacturerSpecificData(MFR_ID) ?: return
        if (d.size < BT_HEADER) return
        val hdr = Blota.parse(d) ?: return
        if (hdr.channel != BT_CHANNEL) return
        val type = hdr.type
        if (type != TYPE_TEST && type != TYPE_REPORT) return
        val run = d[4].toInt() and 0xFF
        if (run != rxRun) {
            rxRun = run
            rx = newRx()
            chunks.fill(null)
            chunkCount = 0
            senderInfo = null
            curStep = -1
            versionMismatch = false
            say("big test: new run $run detected")
        }
        if (type == TYPE_TEST) {
            if ((d[6].toInt() and 0xFF) != BT_VERSION) {
                versionMismatch = true
                return
            }
            val step = d[5].toInt() and 0xFF
            if (step >= BIG_STEPS.size) return
            val s = rx[step]
            val seqv = d[3].toInt() and 0xFF
            s.cb++
            if (s.rssiN == 0) {
                s.rssiMin = r.rssi
                s.rssiMax = r.rssi
            } else {
                if (r.rssi < s.rssiMin) s.rssiMin = r.rssi
                if (r.rssi > s.rssiMax) s.rssiMax = r.rssi
            }
            s.rssiSum += r.rssi
            s.rssiN++
            if (Build.VERSION.SDK_INT >= 26) s.legacy = r.isLegacy.toString()
            curStep = step
            s.arr.add(((r.timestampNanos / 1_000_000L) shl 8) or seqv.toLong())
            if (s.seen[seqv]) {
                s.dup++
                return
            }
            s.seen[seqv] = true
            s.unique++
            if (seqv > s.maxSeq) s.maxSeq = seqv
            val t = r.timestampNanos
            if (s.prevNs != 0L) {
                val ms = (t - s.prevNs) / 1e6
                if (ms < s.ivMin) s.ivMin = ms
                if (ms > s.ivMax) s.ivMax = ms
                s.ivSum += ms
                s.ivN++
                if (ms > BIG_STEPS[step].intervalMs * 1.5) s.gaps++
            }
            s.prevNs = t
        } else {
            val idx = d[5].toInt() and 0xFF
            val cnt = d[6].toInt() and 0xFF
            if (cnt == 0 || idx >= cnt) return
            if (chunkCount != cnt) {
                chunkCount = cnt
                chunks.fill(null)
                senderInfo = null
            }
            if (chunks[idx] == null) {
                chunks[idx] = d.copyOfRange(BT_HEADER, d.size)
                tryAssemble()
            }
        }
    }

    private fun tryAssemble() {
        for (i in 0 until chunkCount) if (chunks[i] == null) return
        val out = ByteArrayOutputStream()
        for (i in 0 until chunkCount) out.write(chunks[i]!!)
        senderInfo = parseSenderReport(out.toByteArray())
        say(if (senderInfo != null) "sender report received" else "sender report unreadable")
    }

    private fun parseSenderReport(b: ByteArray): SenderInfo? {
        try {
            var p = 0
            fun u8(): Int = b[p++].toInt() and 0xFF
            fun u16(): Int {
                val lo = u8()
                val hi = u8()
                return lo or (hi shl 8)
            }
            fun str(): String {
                val n = u8()
                val s = String(b, p, n, Charsets.US_ASCII)
                p += n
                return s
            }
            if (u8() != BT_VERSION) return null
            val model = str()
            val rel = str()
            val sdk = u8()
            val caps = u8()
            val maxLen = u16()
            val note = str()
            val n = u8()
            val steps = ArrayList<IntArray>()
            for (i in 0 until n) {
                val st = u8()
                val tk = u16()
                val ok = u16()
                val fl = u16()
                val lt = u16()
                steps.add(intArrayOf(st, tk, ok, fl, lt))
            }
            return SenderInfo(model, rel, sdk, caps, maxLen, note, steps)
        } catch (e: Exception) {
            return null
        }
    }

    // ================================================================ text output

    fun statusText(): String = when (kind) {
        0 -> "Big Test idle"
        1 -> "BIG TEST SEND: $phase" + if (running && stepIdx in BIG_STEPS.indices) "  (ticks $ticks)" else ""
        else -> {
            val got = (0 until chunkCount).count { chunks[it] != null }
            val info = when {
                versionMismatch -> "schedule version mismatch: install the same build on both devices"
                rxRun < 0 -> "waiting for sender..."
                else -> "run $rxRun, latest step seen: ${if (curStep >= 0) curStep else "-"}, " +
                    "report chunks $got/$chunkCount${if (senderInfo != null) " (complete)" else ""}"
            }
            "BIG TEST RECEIVE ${if (running) "running" else "stopped"}: $info"
        }
    }

    fun reportText(): String {
        if (kind == 0) return ""
        val sb = StringBuilder()
        val me = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        if (kind == 1) {
            sb.append("== BLE Lab BIG TEST report (sender view) ==\n")
            sb.append("Sender: $me\n")
            sb.append("Sender caps: ${capsText(capsByte(), myMaxLen())}\n")
            if (sentNote.isNotEmpty()) sb.append("Note: $sentNote\n")
            sb.append("run id $runId, schedule v$BT_VERSION\n\n")
            for (i in BIG_STEPS.indices) {
                val st = BIG_STEPS[i]
                val r = res[i]
                sb.append("[$i] ${st.name}\n")
                sb.append("  TX: ${statusName(r.status)}")
                if (r.status == ST_RAN || r.status == ST_RAN_FALLBACK) {
                    sb.append(" ticks ${r.ticks} confirmed ${r.ok} failed ${r.fail} lateMax ${r.late}ms")
                }
                if (r.detail.isNotEmpty()) sb.append(" [${r.detail}]")
                sb.append("\n")
            }
            return sb.toString()
        }

        sb.append("== BLE Lab BIG TEST report (receiver view) ==\n")
        sb.append("Receiver: $me, hw filter $rxHw\n")
        sb.append("Receiver caps: ${capsText(capsByte(), myMaxLen())}\n")
        val myNote = noteProvider()
        if (myNote.isNotEmpty()) sb.append("Receiver note: $myNote\n")
        val si = senderInfo
        if (si != null) {
            sb.append("Sender: ${si.model}, Android ${si.release} (API ${si.sdk})\n")
            sb.append("Sender caps: ${capsText(si.caps, si.maxLen)}\n")
            if (si.note.isNotEmpty()) sb.append("Sender note: ${si.note}\n")
        } else {
            val got = (0 until chunkCount).count { chunks[it] != null }
            sb.append("Sender report: not received (chunks $got/$chunkCount)\n")
        }
        sb.append("run id $rxRun, schedule v$BT_VERSION\n\n")
        for (i in BIG_STEPS.indices) {
            val st = BIG_STEPS[i]
            val s = rx[i]
            val sx = si?.steps?.getOrNull(i)
            sb.append("[$i] ${st.name}\n")
            if (st.probe) {
                sb.append("  sender-only check: ${if (sx != null) statusName(sx[0]) else "sender report not received"}\n")
                continue
            }
            if (s.cb == 0) {
                sb.append("  RX: nothing received\n")
            } else {
                val senderRan = sx != null && (sx[0] == ST_RAN || sx[0] == ST_RAN_FALLBACK)
                val expected = if (senderRan) sx!![1] + 1 else s.maxSeq + 1
                val loss = if (expected > 0) maxOf(0.0, (expected - s.unique) * 100.0 / expected) else 0.0
                val rssiAvg = if (s.rssiN > 0) (s.rssiSum / s.rssiN).toInt() else 0
                val ivAvg = if (s.ivN > 0) s.ivSum / s.ivN else 0.0
                val ivMin = if (s.ivN > 0) s.ivMin else 0.0
                sb.append("  RX: unique ${s.unique}/$expected loss ${f1(loss)}% dup ${s.dup} callbacks ${s.cb} ")
                sb.append("rssi avg $rssiAvg (${s.rssiMin}..${s.rssiMax}) legacy=${s.legacy}\n")
                sb.append("      interval ms min/avg/max ${f1(ivMin)}/${f1(ivAvg)}/${f1(s.ivMax)} gaps>1.5x ${s.gaps}\n")
                // what the walkie-talkie receiver would actually play: packets must be in order, so late ones are lost
                val sim = HOLD_TRIALS.joinToString(" / ") { h ->
                    val played = simulateHold(s.arr, h)
                    f1(if (expected > 0) maxOf(0.0, (expected - played) * 100.0 / expected) else 0.0)
                }
                sb.append("      walkie loss, reorder hold ${HOLD_TRIALS.joinToString("/")} ms (0 = off): $sim %\n")
            }
            if (sx != null) {
                sb.append("  TX: ${statusName(sx[0])}")
                if (sx[0] == ST_RAN || sx[0] == ST_RAN_FALLBACK) {
                    sb.append(" ticks ${sx[1]} confirmed ${sx[2]} failed ${sx[3]} lateMax ${sx[4]}ms")
                }
                sb.append("\n")
            }
        }
        return sb.toString()
    }
}

/**
 * Several advertising sets carrying the same payload, started a fraction of the 100 ms advertising
 * interval apart so their transmissions interleave. Each payload is then on the air several times
 * as often, without any extra data.
 */
internal class MultiTx(
    private val handler: Handler,
    private val parts: List<Tx>,
    private val staggerMs: Long
) : Tx {
    private var last: AdvertiseData? = null
    private val started = BooleanArray(parts.size)
    private var gen = 0
    private var lateStartFailures = 0

    override fun start(d: AdvertiseData) {
        last = d
        gen++
        val g = gen
        parts[0].start(d)
        started[0] = true
        for (i in 1 until parts.size) {
            handler.postDelayed({
                if (g == gen) {
                    val latest = last
                    if (latest != null) {
                        try {
                            parts[i].start(latest)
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
        last = d
        for (i in parts.indices) if (started[i]) parts[i].update(d)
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