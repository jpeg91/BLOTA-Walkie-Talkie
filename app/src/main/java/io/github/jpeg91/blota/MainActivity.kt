package io.github.jpeg91.blota

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

// BLE Lab: capability report + TX/RX timing test for advertising-based voice transport.
// Run TX on one device and RX on another. One transmitter at a time (no sender ID by design).

internal const val MFR_ID = 0xFFFF
internal const val CHANNEL: Byte = 1

internal fun advErr(code: Int) = when (code) {
    1 -> "DATA_TOO_LARGE"
    2 -> "TOO_MANY_ADVERTISERS"
    3 -> "ALREADY_STARTED"
    4 -> "INTERNAL_ERROR"
    5 -> "FEATURE_UNSUPPORTED"
    else -> "code $code"
}

internal fun f1(v: Double) = String.format(Locale.US, "%.1f", v)

// ---------------------------------------------------------------- transmitters

internal interface Tx {
    fun start(d: AdvertiseData)
    fun update(d: AdvertiseData)
    fun stop()
    fun summary(): String
    fun okCount(): Int
    fun failCount(): Int
}

/** AdvertisingSet transmitter (API 26+). legacy=false -> BLE 5 extended, legacy=true -> 31-byte legacy PDU. */
@SuppressLint("NewApi", "MissingPermission")
internal class SetTx(
    private val adv: BluetoothLeAdvertiser,
    private val legacy: Boolean,
    private val coded: Boolean,
    private val say: (String) -> Unit
) : Tx {
    private var set: AdvertisingSet? = null
    private var ok = 0
    private var fail = 0

    private val cb = object : AdvertisingSetCallback() {
        override fun onAdvertisingSetStarted(s: AdvertisingSet?, txPower: Int, status: Int) {
            if (status == AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                set = s
                say("set started, tx power $txPower dBm")
            } else {
                fail++
                say("set start FAILED: ${advErr(status)}")
            }
        }

        override fun onAdvertisingDataSet(s: AdvertisingSet?, status: Int) {
            if (status == AdvertisingSetCallback.ADVERTISE_SUCCESS) ok++ else {
                fail++
                if (fail <= 5) say("data update FAILED: ${advErr(status)}")
            }
        }

        override fun onAdvertisingSetStopped(s: AdvertisingSet?) {
            say("set stopped")
        }
    }

    override fun start(d: AdvertiseData) {
        val pb = AdvertisingSetParameters.Builder()
            .setLegacyMode(legacy)
            .setConnectable(false)
            .setScannable(false)
            .setInterval(AdvertisingSetParameters.INTERVAL_LOW)
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH)
        if (coded && !legacy) {
            pb.setPrimaryPhy(BluetoothDevice.PHY_LE_CODED)
            pb.setSecondaryPhy(BluetoothDevice.PHY_LE_CODED)
        }
        adv.startAdvertisingSet(pb.build(), d, null, null, null, cb)
    }

    override fun update(d: AdvertiseData) {
        set?.setAdvertisingData(d)
    }

    override fun stop() {
        adv.stopAdvertisingSet(cb)
        set = null
    }

    override fun summary() = "controller confirmed updates ok=$ok fail=$fail"

    override fun okCount() = ok

    override fun failCount() = fail
}

/** Works on any API: stop+start advertising on every tick (only option below API 26). */
@SuppressLint("MissingPermission")
internal class RestartTx(
    private val adv: BluetoothLeAdvertiser,
    private val say: (String) -> Unit
) : Tx {
    private var ok = 0
    private var fail = 0
    private var sentNs = 0L
    private var sumMs = 0.0
    private var maxMs = 0.0

    private val settings = AdvertiseSettings.Builder()
        .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
        .setConnectable(false)
        .setTimeout(0)
        .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
        .build()

    private val cb = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            ok++
            val ms = (SystemClock.elapsedRealtimeNanos() - sentNs) / 1e6
            sumMs += ms
            if (ms > maxMs) maxMs = ms
        }

        override fun onStartFailure(errorCode: Int) {
            fail++
            if (fail <= 5) say("start FAILED: ${advErr(errorCode)}")
        }
    }

    override fun start(d: AdvertiseData) {
        sentNs = SystemClock.elapsedRealtimeNanos()
        adv.startAdvertising(settings, d, cb)
    }

    override fun update(d: AdvertiseData) {
        adv.stopAdvertising(cb)
        sentNs = SystemClock.elapsedRealtimeNanos()
        adv.startAdvertising(settings, d, cb)
    }

    override fun stop() {
        adv.stopAdvertising(cb)
    }

    override fun okCount() = ok

    override fun failCount() = fail

    override fun summary(): String {
        val avg = if (ok > 0) sumMs / ok else 0.0
        return "restarts ok=$ok fail=$fail, start latency avg=${f1(avg)} ms max=${f1(maxMs)} ms"
    }
}

// ---------------------------------------------------------------- activity

@SuppressLint("MissingPermission")
class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val adapter: BluetoothAdapter by lazy {
        (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    }

    private lateinit var capsView: TextView
    private lateinit var txView: TextView
    private lateinit var rxView: TextView
    private lateinit var logView: TextView
    private lateinit var intervalEdit: EditText
    private lateinit var sizeEdit: EditText
    private lateinit var hwFilterBox: CheckBox
    private lateinit var rxButton: Button
    private lateinit var codedBox: CheckBox
    private lateinit var noteEdit: EditText
    private lateinit var bigView: TextView
    private lateinit var voiceStatus: TextView
    private lateinit var lossLabel: TextView
    private lateinit var lossBar: SeekBar
    private lateinit var codecSpinner: Spinner
    private lateinit var batchSpinner: Spinner
    private lateinit var repeatBox: CheckBox
    private lateinit var voiceNsBox: CheckBox
    private lateinit var voiceAgcBox: CheckBox
    private lateinit var voiceHpBox: CheckBox
    private val batchChoices = listOf(120, 160, 200, 240, 280, 300, 400)
    private val voice: VoiceLab by lazy { VoiceLab(handler, this::say) { voiceStatus.text = it + "\n" + voice.clipSummary() } }

    private val logLines = ArrayDeque<String>()

    private val big by lazy {
        BigTest(adapter, handler, this::say, { noteEdit.text.toString() }, { hwFilterBox.isChecked })
    }

    // TX state
    private var tx: Tx? = null
    private var txName = "-"
    private var seq = 0
    private var ticks = 0
    private var payloadSize = 27
    private var intervalMs = 200L
    private var nextTickAt = 0L
    private var lateMax = 0L
    private var lastTx: Tx? = null
    private var lastTxInfo = ""

    // RX state
    private var scanning = false
    private var rxStartMs = 0L
    private var rxCallbacks = 0
    private var rxUnique = 0
    private var rxDup = 0
    private var rxMissed = 0
    private var lastSeq = -1
    private var firstNs = 0L
    private var lastNs = 0L
    private var ivMin = Double.MAX_VALUE
    private var ivMax = 0.0
    private var ivSum = 0.0
    private var ivN = 0
    private var ivLong = 0
    private val ivBuckets = IntArray(5)
    private var rxStopMs = 0L
    private var lastSize = 0
    private var lastRssi = 0
    private var lastLegacy = "?"

    private val txTick = object : Runnable {
        override fun run() {
            val t = tx ?: return
            val late = SystemClock.uptimeMillis() - nextTickAt
            if (late > lateMax) lateMax = late
            seq = (seq + 1) and 0xFF
            ticks++
            try {
                t.update(buildData())
            } catch (e: Exception) {
                say("TX update rejected: ${e.javaClass.simpleName}: ${e.message}")
                stopTx()
                return
            }
            nextTickAt += intervalMs
            handler.postAtTime(this, nextTickAt)
        }
    }

    private val uiTick = object : Runnable {
        override fun run() {
            refreshStats()
            handler.postDelayed(this, 500)
        }
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = onResult(result)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach { onResult(it) }
        override fun onScanFailed(errorCode: Int) = say("scan FAILED: code $errorCode")
    }

    // ------------------------------------------------------------ UI

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
        }

        fun mono(): TextView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
        }

        fun button(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        fun row(vararg views: View) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            views.forEach { addView(it) }
        }

        capsView = mono()
        txView = mono()
        rxView = mono()
        logView = mono()

        intervalEdit = EditText(this).apply {
            hint = "interval ms"
            setText("200")
            inputType = InputType.TYPE_CLASS_NUMBER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        sizeEdit = EditText(this).apply {
            hint = "payload bytes (blank=auto)"
            inputType = InputType.TYPE_CLASS_NUMBER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        hwFilterBox = CheckBox(this).apply {
            text = "RX: hardware scan filter (manufacturer data)"
            isChecked = true
        }
        codedBox = CheckBox(this).apply {
            text = "TX: Coded PHY (extended set only, long range)"
        }
        noteEdit = EditText(this).apply {
            hint = "note for report (e.g. 1 m, in pocket)"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        bigView = mono().apply { textSize = 11f }
        voiceStatus = mono().apply { text = "Voice Lab idle" }
        lossLabel = TextView(this).apply { text = "simulated packet loss: 15%" }
        lossBar = SeekBar(this).apply {
            max = 50
            progress = 15
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    lossLabel.text = "simulated packet loss: $p%"
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}

                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        codecSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, codecChoices())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        batchSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                batchChoices.map { "$it ms per packet" }
            )
            setSelection(2)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        repeatBox = CheckBox(this).apply { text = "fill lost packets with previous audio (instead of silence)" }
        voiceNsBox = CheckBox(this).apply { text = "record with noise suppression (if the device has it)" }
        voiceAgcBox = CheckBox(this).apply { text = "record with automatic gain control (if the device has it)" }
        voiceHpBox = CheckBox(this).apply { text = "record with high-pass filter (cuts rumble below 120 Hz)" }
        rxButton = button("RX start") { toggleRx() }

        root.addView(capsView)
        root.addView(row(button("Refresh caps") { refreshCaps() }, button("Copy report") { copyReport() }))
        root.addView(TextView(this).apply { text = "\n-- BIG TEST (automatic, uses two devices) --" })
        root.addView(noteEdit)
        root.addView(row(button("Big Test - Send") { startBigSend() }, button("Big Test - Receive") { startBigReceive() }))
        root.addView(row(button("Stop Big Test") { big.stop() }, button("Copy big report") { copyBigReport() }))
        root.addView(bigView)
        root.addView(TextView(this).apply { text = "\n-- VOICE LAB (record, codec, simulated loss, play) --" })
        root.addView(voiceNsBox)
        root.addView(voiceAgcBox)
        root.addView(voiceHpBox)
        root.addView(row(button("Record A (5 s)") { voiceRecord(0) }, button("Record B (5 s)") { voiceRecord(1) }))
        root.addView(row(button("Play A original") { voice.playOriginal(0) }, button("Play B original") { voice.playOriginal(1) }))
        root.addView(row(button("B = A with high-pass (same recording)") { voice.copyAToBWithHighPass() }))
        root.addView(row(codecSpinner, batchSpinner))
        root.addView(lossLabel)
        root.addView(lossBar)
        root.addView(repeatBox)
        root.addView(
            row(
                button("Play A via codec") { voicePlay(0, lossBar.progress) },
                button("Play B via codec") { voicePlay(1, lossBar.progress) }
            )
        )
        root.addView(
            row(
                button("A then B via codec") { voicePlayBoth(lossBar.progress) },
                button("A then B, no loss") { voicePlayBoth(0) }
            )
        )
        root.addView(voiceStatus)
        root.addView(TextView(this).apply { text = "\n-- TRANSMIT --" })
        root.addView(row(intervalEdit, sizeEdit))
        root.addView(codedBox)
        root.addView(row(button("TX extended set") { startTx(0) }, button("TX legacy set") { startTx(1) }))
        root.addView(row(button("TX legacy restart") { startTx(2) }, button("Stop TX") { stopTx() }))
        root.addView(txView)
        root.addView(TextView(this).apply { text = "\n-- RECEIVE --" })
        root.addView(hwFilterBox)
        root.addView(row(rxButton, button("Reset RX stats") { resetRx() }))
        root.addView(rxView)
        root.addView(TextView(this).apply { text = "\n-- LOG --" })
        root.addView(logView)

        setContentView(ScrollView(this).apply { addView(root) })

        if (!hasPerms()) requestPerms()
        refreshCaps()
        handler.post(uiTick)
    }

    override fun onDestroy() {
        big.stop()
        stopTx()
        if (scanning) stopRx()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        refreshCaps()
    }

    // ------------------------------------------------------------ permissions

    private fun neededPerms(): Array<String> = when {
        Build.VERSION.SDK_INT >= 31 -> arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT
        )
        Build.VERSION.SDK_INT >= 23 -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        else -> emptyArray()
    }

    private fun hasPerms() = Build.VERSION.SDK_INT < 23 ||
        neededPerms().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun requestPerms() {
        if (Build.VERSION.SDK_INT >= 23) requestPermissions(neededPerms(), 1)
    }

    private fun ready(): Boolean {
        if (!hasPerms()) {
            requestPerms()
            say("grant the permission prompt, then tap again")
            return false
        }
        if (!adapter.isEnabled) {
            say("Bluetooth is off")
            return false
        }
        return true
    }

    // ------------------------------------------------------------ capabilities

    private fun refreshCaps() {
        val sb = StringBuilder()
        sb.append("Device: ${Build.MANUFACTURER} ${Build.MODEL}\n")
        sb.append("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
        sb.append("Bluetooth on: ${adapter.isEnabled}\n")
        sb.append("Multi-advertisement: ${adapter.isMultipleAdvertisementSupported}\n")
        sb.append("Offloaded filtering: ${adapter.isOffloadedFilteringSupported}\n")
        if (Build.VERSION.SDK_INT >= 26) {
            sb.append("Extended advertising: ${adapter.isLeExtendedAdvertisingSupported}\n")
            sb.append("Max adv data length: ${adapter.leMaximumAdvertisingDataLength} bytes\n")
            sb.append("LE 2M PHY: ${adapter.isLe2MPhySupported}\n")
            sb.append("LE Coded PHY: ${adapter.isLeCodedPhySupported}\n")
            sb.append("Periodic advertising: ${adapter.isLePeriodicAdvertisingSupported}\n")
        } else {
            sb.append("API < 26: legacy advertising only, no AdvertisingSet\n")
        }
        sb.append("Permissions granted: ${hasPerms()}\n")
        sb.append("Codec 2 native library loaded: ${Codec2Native.available}\n")
        if (Build.VERSION.SDK_INT in 23..30) sb.append("Note: Location services must be ON to scan.\n")
        capsView.text = sb.toString()
    }

    // ------------------------------------------------------------ TX

    private fun buildData(): AdvertiseData {
        val b = ByteArray(payloadSize) { 0x55 }
        b[0] = CHANNEL
        b[1] = seq.toByte()
        b[2] = 0
        return AdvertiseData.Builder()
            .addManufacturerData(MFR_ID, b)
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .build()
    }

    /** mode: 0 = extended set, 1 = legacy set, 2 = legacy stop/start */
    private fun startTx(mode: Int) {
        if (!ready()) return
        big.stop()
        stopTx()
        val advr = adapter.bluetoothLeAdvertiser
        if (advr == null) {
            say("no advertiser available")
            return
        }
        if (mode < 2 && Build.VERSION.SDK_INT < 26) {
            say("AdvertisingSet needs API 26+")
            return
        }
        if (mode == 0 && !adapter.isLeExtendedAdvertisingSupported) {
            say("extended advertising not supported on this device")
            return
        }
        if (mode == 0 && codedBox.isChecked && !adapter.isLeCodedPhySupported) {
            say("Coded PHY not supported on this device")
            return
        }
        intervalMs = (intervalEdit.text.toString().toLongOrNull() ?: 200L).coerceAtLeast(20L)
        val defaultSize = if (mode == 0) 100 else 27
        payloadSize = (sizeEdit.text.toString().toIntOrNull() ?: defaultSize).coerceIn(3, 1000)

        txName = when (mode) {
            0 -> if (codedBox.isChecked) "extended set (coded PHY)" else "extended set"
            1 -> "legacy set"
            else -> "legacy restart"
        }
        tx = when (mode) {
            0 -> SetTx(advr, false, codedBox.isChecked, this::say)
            1 -> SetTx(advr, true, false, this::say)
            else -> RestartTx(advr, this::say)
        }
        seq = 0
        ticks = 0
        lateMax = 0
        say("TX start: $txName, ${payloadSize}B payload every ${intervalMs}ms")
        try {
            tx?.start(buildData())
        } catch (e: Exception) {
            say("TX start rejected: ${e.javaClass.simpleName}: ${e.message}")
            tx = null
            return
        }
        nextTickAt = SystemClock.uptimeMillis() + intervalMs
        handler.postAtTime(txTick, nextTickAt)
    }

    private fun stopTx() {
        handler.removeCallbacks(txTick)
        tx?.let {
            lastTx = it
            lastTxInfo = "[$txName] ticks=$ticks max tick lateness=$lateMax ms"
            try {
                it.stop()
            } catch (e: Exception) {
                say("TX stop error: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        tx = null
    }

    // ------------------------------------------------------------ RX

    private fun toggleRx() {
        if (scanning) stopRx() else startRx()
    }

    private fun startRx() {
        if (!ready()) return
        big.stop()
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            say("no scanner available")
            return
        }
        val filters = ArrayList<ScanFilter>()
        if (hwFilterBox.isChecked) {
            filters.add(
                ScanFilter.Builder()
                    .setManufacturerData(MFR_ID, byteArrayOf(CHANNEL), byteArrayOf(0xFF.toByte()))
                    .build()
            )
        }
        val sb = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
        if (Build.VERSION.SDK_INT >= 23) {
            sb.setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            sb.setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
        }
        if (Build.VERSION.SDK_INT >= 26) {
            sb.setLegacy(false) // without this, extended advertisements are never reported
            sb.setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
        }
        resetRx()
        scanner.startScan(filters, sb.build(), scanCb)
        scanning = true
        rxButton.text = "RX stop"
        say("RX start (hw filter: ${hwFilterBox.isChecked})")
    }

    private fun stopRx() {
        adapter.bluetoothLeScanner?.stopScan(scanCb)
        scanning = false
        rxStopMs = SystemClock.elapsedRealtime()
        rxButton.text = "RX start"
        say("RX stop")
    }

    private fun resetRx() {
        rxStartMs = SystemClock.elapsedRealtime()
        rxCallbacks = 0
        rxUnique = 0
        rxDup = 0
        rxMissed = 0
        lastSeq = -1
        ivMin = Double.MAX_VALUE
        ivMax = 0.0
        ivSum = 0.0
        ivN = 0
        ivLong = 0
        ivBuckets.fill(0)
    }

    private fun onResult(r: ScanResult) {
        val d = r.scanRecord?.getManufacturerSpecificData(MFR_ID) ?: return
        if (d.size < 3 || d[0] != CHANNEL) return
        rxCallbacks++
        lastSize = d.size
        lastRssi = r.rssi
        lastLegacy = if (Build.VERSION.SDK_INT >= 26) r.isLegacy.toString() else "n/a"
        val s = d[1].toInt() and 0xFF
        if (lastSeq < 0) {
            lastSeq = s
            firstNs = r.timestampNanos
            lastNs = r.timestampNanos
            rxUnique = 1
            return
        }
        if (s == lastSeq) {
            rxDup++
            return
        }
        rxMissed += (s - lastSeq - 1) and 0xFF
        rxUnique++
        val ms = (r.timestampNanos - lastNs) / 1e6
        if (ms < ivMin) ivMin = ms
        if (ms > ivMax) ivMax = ms
        ivSum += ms
        ivN++
        ivBuckets[when {
            ms < 50 -> 0
            ms < 150 -> 1
            ms < 250 -> 2
            ms < 350 -> 3
            else -> 4
        }]++
        if (ms > intervalMs * 1.5) ivLong++
        lastSeq = s
        lastNs = r.timestampNanos
    }

    // ------------------------------------------------------------ status

    private fun refreshStats() {
        bigView.text = big.statusText() + if (big.hasReport()) "\n\n" + big.reportText() else ""
        txView.text = when {
            tx != null -> "TX [$txName] ticks=$ticks seq=$seq max tick lateness=${lateMax} ms\n${tx?.summary()}"
            lastTx != null -> "TX idle. Last run $lastTxInfo\n${lastTx?.summary()}"
            else -> "TX idle"
        }

        // Rates are measured from the first to the last received packet, so a late TX start
        // or a stopped transmitter does not distort them.
        val secs = if (rxUnique > 1) (lastNs - firstNs) / 1e9 else 0.0
        val total = rxUnique + rxMissed
        val lossPct = if (total > 0) rxMissed * 100.0 / total else 0.0
        val avg = if (ivN > 0) ivSum / ivN else 0.0
        val min = if (ivN > 0) ivMin else 0.0
        rxView.text = buildString {
            append("RX ${if (scanning) "running" else "stopped"}\n")
            append("callbacks=$rxCallbacks unique=$rxUnique dup=$rxDup\n")
            append("missed seq=$rxMissed (${f1(lossPct)}% loss)\n")
            append("span first->last packet: ${f1(secs)} s\n")
            append("unique/sec=${if (secs > 0) f1((rxUnique - 1) / secs) else "0"} callbacks/sec=${if (secs > 0) f1(rxCallbacks / secs) else "0"} implied TX rate=${if (secs > 0) f1((rxUnique + rxMissed - 1) / secs) else "0"}/s\n")
            append("interval ms: min=${f1(min)} avg=${f1(avg)} max=${f1(ivMax)}\n")
            append("gaps >1.5x interval: $ivLong\n")
            append("interval histogram ms: <50:${ivBuckets[0]} 50-150:${ivBuckets[1]} 150-250:${ivBuckets[2]} 250-350:${ivBuckets[3]} >350:${ivBuckets[4]}\n")
            append("last: ${lastSize}B rssi=$lastRssi legacy=$lastLegacy")
        }
    }

    private fun hasMic() = Build.VERSION.SDK_INT < 23 ||
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun voiceRecord(slot: Int) {
        if (!hasMic()) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            say("grant the microphone permission, then tap Record again")
            return
        }
        voice.record(5, slot, voiceNsBox.isChecked, voiceAgcBox.isChecked, voiceHpBox.isChecked)
    }

    private fun voicePlay(slot: Int, lossPct: Int) {
        voice.playProcessed(
            slot,
            codecSpinner.selectedItem as String,
            batchChoices[batchSpinner.selectedItemPosition],
            lossPct,
            repeatBox.isChecked
        )
    }

    private fun voicePlayBoth(lossPct: Int) {
        voice.playBoth(
            codecSpinner.selectedItem as String,
            batchChoices[batchSpinner.selectedItemPosition],
            lossPct,
            repeatBox.isChecked
        )
    }

    private fun startBigSend() {
        if (!ready()) return
        stopTx()
        if (scanning) stopRx()
        big.startSend()
    }

    private fun startBigReceive() {
        if (!ready()) return
        stopTx()
        if (scanning) stopRx()
        big.startReceive()
    }

    private fun copyBigReport() {
        val t = big.reportText()
        if (t.isEmpty()) {
            say("no big test report yet")
            return
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("BLE Lab big test report", t))
        Toast.makeText(this, "Big report copied", Toast.LENGTH_SHORT).show()
    }

    private fun copyReport() {
        val text = buildString {
            append("== BLE Lab report ==\n")
            append(capsView.text).append("\n")
            append("TX settings: mode=$txName interval=${intervalMs}ms payload=${payloadSize}B\n")
            append(txView.text).append("\n\n")
            append("RX hw filter: ${hwFilterBox.isChecked}\n")
            append(rxView.text).append("\n\n")
            append("-- log --\n").append(logView.text)
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("BLE Lab report", text))
        Toast.makeText(this, "Report copied", Toast.LENGTH_SHORT).show()
    }

    private fun say(msg: String) {
        handler.post {
            val t = SystemClock.elapsedRealtime() / 1000 % 10000
            logLines.addLast("[$t] $msg")
            while (logLines.size > 15) logLines.removeFirst()
            logView.text = logLines.joinToString("\n")
        }
    }
}
