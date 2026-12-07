package com.example.blelab

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.ToggleButton

/**
 * The walkie-talkie. Hold the big button to talk; everyone listening on the same channel hears you.
 * Nothing is paired, nothing goes through a server, and there is no way to tell who is talking.
 */
@SuppressLint("MissingPermission", "ClickableViewAccessibility")
class WalkieActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())

    private lateinit var statusView: TextView
    private lateinit var channelView: TextView
    private lateinit var statsView: TextView
    private lateinit var logView: TextView
    private lateinit var pttButton: Button
    private lateinit var listenButton: Button
    private lateinit var lockButton: Button
    private lateinit var fileButton: Button
    private lateinit var fileLabel: TextView
    private lateinit var replayButton: Button

    private var channel = 1
    private var txMode = M_NONE
    private var resumeListening = false
    private val jitterChoices = listOf(0, 100, 200, 300, 400)

    // the receiver lives in WalkieCore so it can keep listening when this screen is gone
    private val rx: WalkieRx get() = WalkieCore.rx

    private val tx: WalkieTx by lazy {
        WalkieTx(WalkieCore.adapter, handler, this::say) {
            if (!tx.isTalking()) {
                txMode = M_NONE
                rx.muted = false
            }
            updateTxButtons()
        }
    }

    private val ui = object : Runnable {
        override fun run() {
            refreshUi()
            handler.postDelayed(this, 500)
        }
    }

    // ------------------------------------------------------------ UI

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WalkieCore.init(this)
        channel = rx.currentChannel.coerceIn(0, WalkieProtocol.MAX_CHANNEL)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
        }

        fun button(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
        }

        fun row(vararg views: View) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            views.forEach { addView(it) }
        }

        statusView = TextView(this).apply {
            textSize = 20f
            text = "starting..."
        }

        channelView = TextView(this).apply {
            textSize = 30f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val minus = button("-") { changeChannel(-1) }.apply {
            layoutParams = LinearLayout.LayoutParams(160, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val plus = button("+") { changeChannel(1) }.apply {
            layoutParams = LinearLayout.LayoutParams(160, LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        pttButton = Button(this).apply {
            text = "HOLD TO TALK"
            textSize = 26f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 520
            ).apply { topMargin = 24; bottomMargin = 24 }
            setOnTouchListener { _, ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> when (txMode) {
                        M_NONE -> beginTx(M_HOLD, null)
                        M_LOCK -> endTx() // pressing the big button ends a locked transmission
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (txMode == M_HOLD) endTx()
                }
                true
            }
        }

        listenButton = button("Start listening") { toggleListening() }

        val qualitySpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@WalkieActivity,
                android.R.layout.simple_spinner_dropdown_item,
                WalkieProtocol.MODE_LABELS.map { "Send quality: $it" }
            )
            setSelection(WalkieCore.qualityIndex)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    WalkieCore.qualityIndex = pos
                }

                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }

        val setsSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@WalkieActivity,
                android.R.layout.simple_spinner_dropdown_item,
                WalkieCore.SETS_LABELS
            )
            setSelection(WalkieCore.setsChoice)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    WalkieCore.setsChoice = pos
                }

                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }

        val holdSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@WalkieActivity,
                android.R.layout.simple_spinner_dropdown_item,
                WalkieCore.REORDER_CHOICES.map { if (it == 0) "Reorder hold: off" else "Reorder hold: $it ms" }
            )
            setSelection(WalkieCore.REORDER_CHOICES.indexOf(WalkieCore.reorderHoldMs).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    WalkieCore.reorderHoldMs = WalkieCore.REORDER_CHOICES[pos]
                }

                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }

        val jitterSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@WalkieActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("Start delay: auto (adapts)") + jitterChoices.map { "$it ms start delay" }
            )
            setSelection(if (WalkieCore.autoDelay) 0 else jitterChoices.indexOf(rx.jitterMs).coerceAtLeast(0) + 1)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    WalkieCore.autoDelay = pos == 0
                    if (pos > 0) rx.jitterMs = jitterChoices[pos - 1]
                }

                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }
        val fillBox = CheckBox(this).apply {
            text = "fill dropouts with the previous audio (instead of silence)"
            isChecked = rx.fillWithPrevious
            setOnCheckedChangeListener { _, checked -> rx.fillWithPrevious = checked }
        }
        val smoothBox = CheckBox(this).apply {
            text = "smooth timing (stretch or squeeze speech slightly to avoid gaps)"
            isChecked = WalkieCore.smoothTiming
            setOnCheckedChangeListener { _, checked -> WalkieCore.smoothTiming = checked }
        }
        val nsBox = CheckBox(this).apply {
            text = "mic: noise suppression (if the phone has it)"
            isChecked = WalkieCore.micNoiseSuppress
            setOnCheckedChangeListener { _, checked -> WalkieCore.micNoiseSuppress = checked }
        }
        val agcBox = CheckBox(this).apply {
            text = "mic: automatic gain control (if the phone has it)"
            isChecked = WalkieCore.micAutoGain
            setOnCheckedChangeListener { _, checked -> WalkieCore.micAutoGain = checked }
        }
        val hpBox = CheckBox(this).apply {
            text = "mic: high-pass filter (cuts rumble below 120 Hz)"
            isChecked = WalkieCore.micHighPass
            setOnCheckedChangeListener { _, checked -> WalkieCore.micHighPass = checked }
        }
        replayButton = button("Replay last transmission") { toggleReplay() }
        val bgBox = CheckBox(this).apply {
            text = "keep listening in the background (screen off; shows a notification)"
            isChecked = WalkieCore.backgroundListening
            setOnCheckedChangeListener { _, checked ->
                WalkieCore.backgroundListening = checked
                if (checked && Build.VERSION.SDK_INT >= 33 &&
                    this@WalkieActivity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    this@WalkieActivity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
                }
                WalkieCore.syncService(this@WalkieActivity)
            }
        }

        lockButton = button("Lock talk on") { toggleLock() }
        val wakeBox = CheckBox(this).apply {
            text = "hold a CPU wake lock while listening in the background (more reliable, uses more battery)"
            isChecked = WalkieCore.holdWakeLock
            setOnCheckedChangeListener { _, checked ->
                WalkieCore.holdWakeLock = checked
                WalkieCore.syncService(this@WalkieActivity)
            }
        }
        val beepLabel = TextView(this).apply { text = "Roger beep volume: ${WalkieCore.beepPercent}%" }
        val beepBar = SeekBar(this).apply {
            max = 100
            progress = WalkieCore.beepPercent
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                    WalkieCore.beepPercent = value
                    beepLabel.text = "Roger beep volume: $value%"
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}

                override fun onStopTrackingTouch(sb: SeekBar?) {
                    rx.previewBeep()
                }
            })
        }
        val pickButton = button("Choose audio file...") { pickAudio() }
        fileLabel = TextView(this).apply { text = fileLabelText() }
        fileButton = button("Broadcast file") { toggleFile() }
        val enhanceBox = CheckBox(this).apply {
            text = "improve file audio (clean resampling, level matching)"
            isChecked = WalkieCore.enhanceFile
            setOnCheckedChangeListener { _, checked ->
                WalkieCore.enhanceFile = checked
                val u = WalkieCore.loadedUri
                if (u != null && !tx.isTalking()) loadFile(u) // re-decode the loaded file the new way
            }
        }
        val loopToggle = ToggleButton(this).apply {
            textOn = "Loop: ON"
            textOff = "Loop: OFF"
            isChecked = WalkieCore.loopFile
            setOnCheckedChangeListener { _, checked -> WalkieCore.loopFile = checked }
        }
        val testBedButton = button("Open test bed (BLE Lab)") { openTestBed() }

        statsView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
        }
        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
        }

        root.addView(statusView)
        root.addView(TextView(this).apply { text = "\nChannel" })
        root.addView(row(minus, channelView, plus))
        root.addView(pttButton)
        root.addView(lockButton)
        root.addView(replayButton)
        root.addView(qualitySpinner)
        root.addView(setsSpinner)
        root.addView(listenButton)
        root.addView(jitterSpinner)
        root.addView(holdSpinner)
        root.addView(fillBox)
        root.addView(smoothBox)
        root.addView(nsBox)
        root.addView(agcBox)
        root.addView(hpBox)
        root.addView(bgBox)
        root.addView(wakeBox)
        root.addView(beepLabel)
        root.addView(beepBar)
        root.addView(TextView(this).apply { text = "\n-- broadcast an audio file --" })
        root.addView(pickButton)
        root.addView(fileLabel)
        root.addView(row(fileButton, loopToggle))
        root.addView(enhanceBox)
        root.addView(TextView(this).apply { text = "\n" })
        root.addView(testBedButton)
        root.addView(TextView(this).apply { text = "\n-- stats --" })
        root.addView(statsView)
        root.addView(TextView(this).apply { text = "\n-- log --" })
        root.addView(logView)
        setContentView(ScrollView(this).apply { addView(root) })

        updateChannelLabel()
        handler.post(ui)
        if (!Codec2Native.available) {
            say("Codec 2 is not in this build, so the walkie-talkie cannot run. See the BLE Lab app.")
        } else if (hasPerms()) {
            if (rx.isListening) listenButton.text = "Stop listening" else startListening()
        } else {
            requestPerms()
        }
    }

    override fun onResume() {
        super.onResume()
        if (resumeListening) { // coming back from the test bed
            resumeListening = false
            startListening()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        val uri = data?.data
        if (code != REQ_AUDIO || result != RESULT_OK || uri == null) return
        loadFile(uri)
    }

    private fun loadFile(uri: Uri) {
        val app = applicationContext
        val enhance = WalkieCore.enhanceFile
        fileLabel.text = "decoding..."
        Thread {
            try {
                val name = AudioImport.displayName(app, uri)
                val pcm = AudioImport.decode(app, uri, enhance)
                handler.post {
                    WalkieCore.loadedPcm = pcm
                    WalkieCore.loadedName = name
                    WalkieCore.loadedUri = uri
                    fileLabel.text = fileLabelText()
                    say("loaded $name: ${pcm.size / 8000} s at 8 kHz mono" + if (enhance) " (improved)" else "")
                }
            } catch (e: Throwable) {
                handler.post {
                    fileLabel.text = fileLabelText()
                    say("could not read that file: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
        }.start()
    }

    override fun onDestroy() {
        tx.stop()
        // keep listening only if the user asked for background listening
        if (!(WalkieCore.backgroundListening && rx.isListening)) {
            rx.stop()
            WalkieCore.syncService(this)
        }
        handler.removeCallbacks(ui) // leave the transmitter's tail-stop message to finish
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        if (code == 1 && hasPerms() && Codec2Native.available) startListening()
    }

    // ------------------------------------------------------------ permissions

    private fun neededPerms(): Array<String> = when {
        Build.VERSION.SDK_INT >= 31 -> arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.RECORD_AUDIO
        )
        Build.VERSION.SDK_INT >= 23 -> arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.RECORD_AUDIO
        )
        else -> emptyArray()
    }

    private fun hasPerms() = Build.VERSION.SDK_INT < 23 ||
        neededPerms().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun requestPerms() {
        if (Build.VERSION.SDK_INT >= 23) requestPermissions(neededPerms(), 1)
    }

    private fun ready(): Boolean {
        if (!Codec2Native.available) {
            say("Codec 2 is not in this build")
            return false
        }
        if (!hasPerms()) {
            requestPerms()
            say("grant the permission prompts, then try again")
            return false
        }
        if (!WalkieCore.adapter.isEnabled) {
            say("Bluetooth is off")
            return false
        }
        return true
    }

    // ------------------------------------------------------------ actions

    private fun startListening() {
        if (!ready()) return
        rx.currentChannel = channel
        if (rx.start()) {
            listenButton.text = "Stop listening"
            WalkieCore.syncService(this)
        }
    }

    private fun toggleListening() {
        if (rx.isListening) {
            rx.stop()
            listenButton.text = "Start listening"
            WalkieCore.syncService(this)
        } else {
            startListening()
        }
    }

    private fun changeChannel(delta: Int) {
        channel = (channel + delta).coerceIn(0, WalkieProtocol.MAX_CHANNEL)
        updateChannelLabel()
        rx.setChannel(channel)
        WalkieCore.syncService(this) // refreshes the notification text
    }

    private fun updateChannelLabel() {
        channelView.text = channel.toString()
    }

    /** Starts a transmission from the microphone (src == null) or a file; mode says which button owns it. */
    private fun beginTx(mode: Int, src: FrameSource?): Boolean {
        if (!ready()) return false
        rx.muted = true
        tx.modeIndex = WalkieCore.qualityIndex
        tx.parallelSets = WalkieCore.setsCount
        tx.interleave = WalkieCore.setsInterleaved
        tx.micNoiseSuppress = WalkieCore.micNoiseSuppress
        tx.micAutoGain = WalkieCore.micAutoGain
        tx.micHighPass = WalkieCore.micHighPass
        val ok = if (src == null) tx.start(channel) else tx.startWith(channel, src)
        if (ok) txMode = mode else rx.muted = false
        updateTxButtons()
        return ok
    }

    private fun endTx() {
        txMode = M_NONE
        tx.stop()
        updateTxButtons()
    }

    private fun toggleLock() {
        if (txMode == M_LOCK) endTx() else if (txMode == M_NONE) beginTx(M_LOCK, null)
    }

    private fun toggleReplay() {
        if (rx.isReplaying) {
            rx.stopReplay()
        } else if (!rx.replay()) {
            say(if (rx.hasReplay) "cannot replay while talking or receiving" else "nothing to replay yet")
        }
    }

    private fun toggleFile() {
        if (txMode == M_FILE) {
            endTx()
        } else if (txMode == M_NONE) {
            val pcm = WalkieCore.loadedPcm
            if (pcm == null) {
                say("choose an audio file first")
                return
            }
            beginTx(M_FILE, PcmFileSource(pcm) { WalkieCore.loopFile })
        }
    }

    private fun updateTxButtons() {
        pttButton.text = if (txMode == M_NONE) "HOLD TO TALK" else "TRANSMITTING"
        lockButton.text = if (txMode == M_LOCK) "Stop locked talk" else "Lock talk on"
        fileButton.text = if (txMode == M_FILE) "Stop broadcast" else "Broadcast file"
    }

    private fun pickAudio() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(i, REQ_AUDIO)
    }

    private fun fileLabelText(): String {
        val p = WalkieCore.loadedPcm ?: return "No file chosen"
        val secs = p.size / 8000
        return "${WalkieCore.loadedName} (${secs / 60}:${(secs % 60).toString().padStart(2, '0')})"
    }

    /** The test bed uses the same radio channel, so listening and talking pause while it is open. */
    private fun openTestBed() {
        if (txMode != M_NONE) endTx()
        resumeListening = rx.isListening
        if (rx.isListening) {
            rx.stop()
            listenButton.text = "Start listening"
            WalkieCore.syncService(this)
        }
        startActivity(Intent(this, MainActivity::class.java))
    }

    // ------------------------------------------------------------ status

    private fun refreshUi() {
        statusView.text = if (tx.isTalking()) "TRANSMITTING on channel $channel" else WalkieCore.rxState
        statsView.text = "sent packets:     ${tx.packetsSent}\n" +
            "received packets: ${rx.received}\n" +
            "missed (est.):    ${rx.lostEstimate}\n" +
            "repeats dropped:  ${rx.repeats}\n" +
            "reordered (saved): ${rx.reordered}\n" +
            "too late (lost):  ${rx.tooLate}\n" +
            "last signal:      ${rx.lastRssi} dBm\n" +
            "receiving mode:  ${WalkieProtocol.MODES[rx.lastMode]}\n" +
            "start delay now:  ${if (WalkieCore.autoDelay) "${rx.autoDelayMs} ms (auto)" else "${rx.jitterMs} ms (fixed)"}\n" +
            "underruns:        last ${rx.lastUnderruns}, total ${rx.totalUnderruns}\n" +
            "stretched/squeezed: ${rx.stretchedUp} / ${rx.stretchedDown}"
        replayButton.isEnabled = rx.hasReplay
        replayButton.text = when {
            rx.isReplaying -> "Stop replay"
            rx.hasReplay -> "Replay last transmission (${"%.1f".format(rx.replaySeconds)} s)"
            else -> "Replay last transmission (none yet)"
        }
        logView.text = WalkieCore.logText()
    }

    private fun say(msg: String) = WalkieCore.say(msg)

    private companion object {
        const val M_NONE = 0
        const val M_HOLD = 1
        const val M_LOCK = 2
        const val M_FILE = 3
        const val REQ_AUDIO = 3
    }
}
