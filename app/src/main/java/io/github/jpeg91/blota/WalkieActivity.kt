package io.github.jpeg91.blota

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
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
    private lateinit var busyView: TextView
    private lateinit var signalView: TextView
    private lateinit var signalBar: ProgressBar
    private lateinit var voxBox: CheckBox

    private var channel = 1

    // which control owns the current transmission; kept in WalkieCore so hands-free can outlive this screen
    private var txMode: Int
        get() = WalkieCore.txMode
        set(v) {
            WalkieCore.txMode = v
        }
    private var resumeListening = false
    private val jitterChoices = listOf(0, 100, 200, 300, 400)

    // the receiver lives in WalkieCore so it can keep listening when this screen is gone
    private val rx: WalkieRx get() = WalkieCore.rx

    // the transmitter and the hands-free mode also live in WalkieCore
    private val tx: WalkieTx get() = WalkieCore.tx
    private val vox: VoxController get() = WalkieCore.vox

    private val ui = object : Runnable {
        override fun run() {
            refreshUi()
            handler.postDelayed(this, 250)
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
            setPadding(dp(12), dp(12), dp(12), dp(24))
        }

        fun button(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(ACCENT)
            background = RippleDrawable(
                ColorStateList.valueOf(0x331B5FC4),
                rounded(TONAL, 10),
                null
            )
            setOnClickListener { onClick() }
        }

        fun row(vararg views: View) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            views.forEach { addView(it) }
        }

        statusView = TextView(this).apply {
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(INK)
            text = "starting..."
        }

        channelView = TextView(this).apply {
            textSize = 30f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(INK)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val minus = button("-") { changeChannel(-1) }.apply {
            textSize = 22f
            layoutParams = LinearLayout.LayoutParams(dp(72), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val plus = button("+") { changeChannel(1) }.apply {
            textSize = 22f
            layoutParams = LinearLayout.LayoutParams(dp(72), LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        pttButton = Button(this).apply {
            text = "HOLD TO TALK"
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = rounded(ACCENT, 28)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(170)
            ).apply { topMargin = dp(10); bottomMargin = dp(10) }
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
        busyView = TextView(this).apply {
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            text = "..."
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        signalBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        signalView = TextView(this).apply {
            textSize = 13f
            setTextColor(MUTED)
        }
        val lockoutBox = CheckBox(this).apply {
            text = "talk lockout: do not start talking while someone else is talking"
            isChecked = WalkieCore.talkLockout
            setOnCheckedChangeListener { _, checked -> WalkieCore.talkLockout = checked }
        }
        val focusSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@WalkieActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf(
                    "Other audio: leave alone",
                    "Other audio: lower while receiving",
                    "Other audio: pause while receiving"
                )
            )
            setSelection(WalkieCore.focusMode)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    WalkieCore.focusMode = pos
                }

                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }
        voxBox = CheckBox(this).apply {
            text = "hands-free (VOX): talks when you speak. Starts off each time the app is opened"
            isChecked = WalkieCore.voxWanted // true if it was kept running in the background
            setOnCheckedChangeListener { box, checked ->
                if (!checked) {
                    WalkieCore.voxOff(this@WalkieActivity)
                } else if (!ready() || !WalkieCore.voxOn(this@WalkieActivity)) {
                    box.isChecked = false
                }
            }
        }
        val bgVoxBox = CheckBox(this).apply {
            text = "also run hands-free in the background (screen off, microphone open, shows a notification)"
            isChecked = WalkieCore.backgroundVox
            setOnCheckedChangeListener { _, checked ->
                WalkieCore.backgroundVox = checked
                if (checked) askNotificationPermission()
                WalkieCore.syncService(this@WalkieActivity)
            }
        }
        val reminderBox = CheckBox(this).apply {
            text = "remind me every 30 minutes while hands-free runs in the background"
            isChecked = WalkieCore.voxReminder
            setOnCheckedChangeListener { _, checked -> WalkieCore.voxReminder = checked }
        }
        val voxSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@WalkieActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf(
                    "VOX sensitivity: low (loud voice)",
                    "VOX sensitivity: medium",
                    "VOX sensitivity: high (quiet voice)"
                )
            )
            setSelection(WalkieCore.voxSensitivity)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    WalkieCore.voxSensitivity = pos
                    vox.sensitivity = pos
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
            text = "mic: noise suppression (if the device has it)"
            isChecked = WalkieCore.micNoiseSuppress
            setOnCheckedChangeListener { _, checked -> WalkieCore.micNoiseSuppress = checked }
        }
        val agcBox = CheckBox(this).apply {
            text = "mic: automatic gain control (if the device has it)"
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
            text = "keep running in the background (screen off; shows a notification)"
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
        val quitButton = button("Quit BLOTA completely") { quitApp() }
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
        val aboutButton = button("About this app") { openAbout() }

        statsView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
        }
        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
        }

        // everything that was on this screen is still here, just grouped; tap a heading to fold a group,
        // and tap the ? at the top of a card for its explanations
        lockButton.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        replayButton.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        fileButton.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        loopToggle.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

        root.addView(row(
            TextView(this).apply {
                text = "BLOTA Walkie-Talkie"
                textSize = 20f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(INK)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            },
            button("About") { openAbout() }
        ))
        root.addView(card().apply {
            addView(cardHeader("STATUS", listOf(
                Help("What this shows",
                    "What the radio is doing right now. The coloured bar says whether anyone is " +
                        "talking on your channel, and the meter shows how strong their signal is."),
                Help("The coloured bar",
                    "Blue: you are transmitting. Red: someone on your channel is being received. " +
                        "Green: the channel is clear. Grey: you are not listening, so busy or clear " +
                        "is not known."),
                Help("Who is talking",
                    "Each time someone starts talking, their device picks a random number from " +
                        "0 to 15 and sends it with every packet. The screen shows it as " +
                        "\"talker N\". Your device follows one talker at a time, like a radio, " +
                        "and ignores anyone else who talks at the same moment. The number is not " +
                        "a name: it can be different every time the same person talks, and now " +
                        "and then two people pick the same one. A future version may show names " +
                        "instead."),
                Help("The signal meter",
                    "Closer to zero is stronger: strong is -60 dBm or better, good is -75 or " +
                        "better, weak is -85 or better, and below that is very weak. It says " +
                        "nothing was heard after 3 seconds of quiet.")
            )))
            addView(statusView)
            addView(busyView)
            addView(signalBar)
            addView(signalView)
        })
        root.addView(card().apply {
            addView(cardHeader("CHANNEL", listOf(
                Help("Channel",
                    "Like choosing a radio frequency: everyone on the same number hears each " +
                        "other. Use - and + to change it, hold the big button to talk and let go " +
                        "to stop."),
                Help("Lock talk and Replay",
                    "Lock talk keeps the microphone open until you press again. Replay plays " +
                        "back the last thing you heard.")
            )))
            addView(row(minus, channelView, plus))
            addView(pttButton)
            addView(row(lockButton, replayButton))
        })
        root.addView(section(
            "Listening",
            listOf(
                Help("Listening",
                    "Your device has to be listening to hear anyone. It listens on the channel " +
                        "shown above."),
                Help("Keep running in the background",
                    "Keeps you hearing the channel with the screen off, and keeps the device's " +
                        "processor awake so listening stays reliable, which uses some battery. " +
                        "Android shows a notification while this is on. On by default."),
                Help("Quit",
                    "Stops listening, hands-free and the background service, removes the " +
                        "notification and closes the app completely. The notification has a Quit " +
                        "button too.")
            ),
            listenButton,
            bgBox,
            quitButton
        ))
        root.addView(section(
            "Sending",
            listOf(
                Help("Sending",
                    "How your voice is sent. Better quality needs more radio packets every " +
                        "second, so it can drop out sooner when you are far away. Listeners " +
                        "follow your choice automatically."),
                Help("Quality",
                    "The lowest setting is the most reliable. Higher ones sound clearer but are " +
                        "more easily spoilt by distance and interference."),
                Help("Parallel sets",
                    "A device can send several broadcasts at once. More sets give each packet a " +
                        "better chance of being heard. Redundant sets send copies; interleaved " +
                        "sets take turns, which lets faster settings work. Needs Android 8 or " +
                        "newer; older devices use 1."),
                Help("Talk lockout",
                    "Stops you starting to talk over someone who is already talking.")
            ),
            qualitySpinner,
            setsSpinner,
            lockoutBox
        ))
        root.addView(section(
            "Microphone",
            listOf(
                Help("Microphone",
                    "Optional clean-up applied to your voice before it is compressed and sent. " +
                        "All off by default. Try one at a time and ask a friend which sounds " +
                        "best."),
                Help("Noise suppression", "Uses the device's own noise reduction, if it has any."),
                Help("Automatic gain control", "Evens out loud and quiet speech, if the device has it."),
                Help("High-pass filter", "Removes low rumble such as wind and handling noise.")
            ),
            nsBox,
            agcBox,
            hpBox
        ))
        root.addView(section(
            "Hands-free (VOX)",
            listOf(
                Help("Hands-free",
                    "Talk without pressing anything: the device listens and starts sending when " +
                        "you speak, and stops after a moment of quiet. It starts off each time " +
                        "the app is opened. Unless you allow it in the background, it only works " +
                        "while this screen is showing."),
                Help("Sensitivity",
                    "Choose high for a quiet voice or a quiet room. Choose low in noisy places " +
                        "so background noise does not set it off."),
                Help("Run in the background",
                    "Lets hands-free keep working with the screen off. The microphone stays open " +
                        "and anything it hears on your channel is sent to everyone listening, so " +
                        "only use this when you mean to. Android shows a notification and a " +
                        "microphone indicator while it runs. It has a Hands-free off button."),
                Help("Reminder",
                    "A reminder notification (with a Hands-free off button) while hands-free is " +
                        "running in the background.")
            ),
            voxBox,
            voxSpinner,
            bgVoxBox,
            reminderBox
        ))
        root.addView(section(
            "Receiving and playback",
            listOf(
                Help("Receiving and playback",
                    "How incoming speech is smoothed out before you hear it. The defaults suit " +
                        "most situations; these settings are for experimenting."),
                Help("Start delay",
                    "Waits a moment before playing so late packets do not leave gaps. Longer is " +
                        "smoother but adds delay. Auto adjusts itself."),
                Help("Reorder hold",
                    "How long to wait for a packet that arrives out of order, so it can be " +
                        "played in the right place."),
                Help("Fill dropouts",
                    "When a packet is lost, plays a quieter repeat of the last sound instead of " +
                        "silence."),
                Help("Smooth timing",
                    "Gently stretches or squeezes the speech so it stays ahead of any gaps."),
                Help("Other audio",
                    "What happens to music or other audio while someone is talking to you. How " +
                        "well this works depends on the other app."),
                Help("Roger beep volume",
                    "The short beep you hear when someone finishes talking. Let go of the " +
                        "slider to hear it.")
            ),
            jitterSpinner,
            holdSpinner,
            fillBox,
            smoothBox,
            focusSpinner,
            beepLabel,
            beepBar
        ))
        root.addView(section(
            "Broadcast an audio file",
            listOf(
                Help("Broadcast an audio file",
                    "Send an audio file over the channel instead of your voice, like a little " +
                        "radio station. Speech works well; music sounds poor because the " +
                        "compressor is designed for voices."),
                Help("Loop", "Loop repeats the file until you press Stop."),
                Help("Improve file audio",
                    "A cleaner conversion of the file, with the volume levelled out.")
            ),
            pickButton,
            fileLabel,
            row(fileButton, loopToggle),
            enhanceBox
        ))
        root.addView(section(
            "Stats",
            listOf(
                Help("Stats",
                    "Counters since the app started, useful for judging how good the radio link " +
                        "is."),
                Help("What the numbers mean",
                    "Missed: packets that never arrived. Repeats dropped: duplicate copies that " +
                        "were ignored. Reordered: packets that arrived out of order but were put " +
                        "right. Too late: packets that arrived after their moment had passed. " +
                        "Talker heard: the random number of whoever is being received now, and of " +
                        "the last talker. Other talkers: packets ignored because someone else was " +
                        "already being followed. My talker tag: the number your device picked for " +
                        "its latest transmission. " +
                        "Engine: the process number and how many playback threads are running " +
                        "(1 while listening, otherwise 0); please report it if it ever shows 2.")
            ),
            statsView
        ))
        root.addView(section(
            "Log",
            listOf(
                Help("Log",
                    "A running diary of what the app is doing. Handy if something is not working.")
            ),
            logView
        ))
        root.addView(section(
            "About and tools",
            listOf(
                Help("About and tools",
                    "What the app is, how it works, and the test bed we use to measure Bluetooth.")
            ),
            aboutButton,
            testBedButton
        ))
        setContentView(ScrollView(this).apply {
            setBackgroundColor(PAGE)
            addView(root)
        })

        updateChannelLabel()
        WalkieCore.txListener = { updateTxButtons() }
        handler.post(ui)
        if (!Codec2Native.available) {
            say("Codec 2 is not in this build, so the walkie-talkie cannot run. See the BLE Lab app.")
        } else if (hasPerms()) {
            if (rx.isListening) listenButton.text = "Stop listening" else startListening()
            askNotificationPermissionOnce()
        } else {
            requestPerms()
        }
    }

    override fun onPause() {
        WalkieCore.uiVisible = false
        // the microphone is not available to a screen that is not showing, unless hands-free
        // was allowed to run in the background (the microphone service keeps it going)
        if (!(WalkieCore.voxWanted && WalkieCore.backgroundVox)) vox.stop()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        WalkieCore.uiVisible = true
        WalkieCore.clearReminder()
        // hands-free may have been switched off from a notification while we were away
        if (voxBox.isChecked && !WalkieCore.voxWanted) voxBox.isChecked = false
        if (WalkieCore.voxWanted && txMode == M_NONE) WalkieCore.startVox() // no-op if it is already running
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
        WalkieCore.txListener = null
        val voxKept = WalkieCore.voxWanted && WalkieCore.backgroundVox
        // a hands-free transmission carries on if hands-free is allowed to run in the background
        if (!(voxKept && txMode == M_VOX)) tx.stop()
        // hands-free stays on only if it may run in the background (or the screen is just being turned round)
        if (!voxKept && !isChangingConfigurations) {
            WalkieCore.voxWanted = false
            vox.stop()
            WalkieCore.clearReminder()
        }
        // keep listening only if the user asked for background listening
        if (!(WalkieCore.backgroundListening && rx.isListening)) {
            rx.stop()
        }
        // Android will not let a screen that has gone start the service, so only refresh or stop a running one
        if (!WalkieCore.needsService() || ListenService.instance != null) WalkieCore.syncService(this)
        handler.removeCallbacks(ui) // leave the transmitter's tail-stop message to finish
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        if (code == 1 && hasPerms() && Codec2Native.available) {
            startListening()
            askNotificationPermissionOnce()
        }
    }

    /** Android 13 and newer shows the background notification only if this is granted. */
    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    /** Background running is on by default, so ask once (when the other permissions are in place). */
    private fun askNotificationPermissionOnce() {
        if (WalkieCore.backgroundListening && !WalkieCore.notificationAsked) {
            WalkieCore.notificationAsked = true
            askNotificationPermission()
        }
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
        if (WalkieCore.talkLockout && rx.isReceiving) {
            say("channel busy: wait for the other person to finish")
            pttButton.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            return false
        }
        val ok = WalkieCore.beginTx(mode, src, channel)
        updateTxButtons()
        return ok
    }

    private fun endTx() {
        WalkieCore.endTx()
        updateTxButtons()
    }

    /** Quit for good: everything stops, the notification goes and the app closes. */
    private fun quitApp() {
        WalkieCore.quit(this)
        finishAndRemoveTask()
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
        pttButton.text = when {
            txMode == M_VOX -> "TRANSMITTING (VOX)"
            txMode != M_NONE -> "TRANSMITTING"
            WalkieCore.talkLockout && rx.isReceiving -> "CHANNEL BUSY"
            else -> "HOLD TO TALK"
        }
        val c = when {
            txMode != M_NONE -> Color.rgb(211, 47, 47)
            WalkieCore.talkLockout && rx.isReceiving -> Color.rgb(138, 143, 152)
            else -> ACCENT
        }
        if (c != pttColor) {
            pttColor = c
            pttButton.background = rounded(c, 28)
        }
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
        if (voxBox.isChecked) voxBox.isChecked = false // the test bed needs the microphone and the radio to itself
        resumeListening = rx.isListening
        if (rx.isListening) {
            rx.stop()
            listenButton.text = "Start listening"
            WalkieCore.syncService(this)
        }
        startActivity(Intent(this, MainActivity::class.java))
    }

    private fun openAbout() {
        startActivity(Intent(this, AboutActivity::class.java))
    }

    // ------------------------------------------------------------ status

    private fun refreshUi() {
        if (voxBox.isChecked && !WalkieCore.voxWanted) voxBox.isChecked = false // switched off from a notification
        statusView.text = if (tx.isTalking()) {
            "TRANSMITTING on channel $channel as talker ${tx.tagSent}"
        } else {
            WalkieCore.rxState
        }
        updateBusyAndSignal()
        updateTxButtons()
        statsView.text = "sent packets:     ${tx.packetsSent}\n" +
            "received packets: ${rx.received}\n" +
            "missed (est.):    ${rx.lostEstimate}\n" +
            "talker heard:     ${if (rx.currentTalker >= 0) "${rx.currentTalker}" else "none"}" +
            (if (rx.lastTalker >= 0) " (last ${rx.lastTalker})" else "") + "\n" +
            "other talkers:    ${rx.otherTalkerPackets} packets ignored\n" +
            "my talker tag:    ${if (WalkieCore.myTag >= 0) "${WalkieCore.myTag}" else "none yet"}\n" +
            "repeats dropped:  ${rx.repeats}\n" +
            "reordered (saved): ${rx.reordered}\n" +
            "too late (lost):  ${rx.tooLate}\n" +
            "last signal:      ${rx.lastRssi} dBm\n" +
            (if (voxBox.isChecked) "VOX:              ${vox.describe()}\n" else "") +
            "receiving mode:  ${WalkieProtocol.MODES[rx.lastMode]}\n" +
            "start delay now:  ${if (WalkieCore.autoDelay) "${rx.autoDelayMs} ms (auto)" else "${rx.jitterMs} ms (fixed)"}\n" +
            "underruns:        last ${rx.lastUnderruns}, total ${rx.totalUnderruns}\n" +
            "stretched/squeezed: ${rx.stretchedUp} / ${rx.stretchedDown}\n" +
            "engine:           process ${android.os.Process.myPid()}, playback threads ${rx.playbackThreads}"
        replayButton.isEnabled = rx.hasReplay
        replayButton.text = when {
            rx.isReplaying -> "Stop replay"
            rx.hasReplay -> "Replay last transmission (${"%.1f".format(rx.replaySeconds)} s)"
            else -> "Replay last transmission (none yet)"
        }
        logView.text = WalkieCore.logText()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    /** One explanation in a card's help pop-up: a short heading and its text. */
    private class Help(val title: String, val text: String)

    /** The small round ? at the top of a card; tapping it opens that card's explanations. */
    private fun helpButton(title: String, items: List<Help>): View = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(36))
        contentDescription = "Help for $title"
        isClickable = true
        setOnClickListener { showHelp(title, items) }
        addView(TextView(this@WalkieActivity).apply {
            text = "?"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(ACCENT)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
                setStroke(dp(1), ACCENT)
            }
        }, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
    }

    /** A pop-up with every explanation for a card, in sections. */
    private fun showHelp(title: String, items: List<Help>) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(4), dp(22), dp(8))
        }
        items.forEachIndexed { i, h ->
            box.addView(TextView(this).apply {
                text = h.title
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(ACCENT)
                setPadding(0, if (i == 0) dp(4) else dp(14), 0, dp(2))
            })
            box.addView(TextView(this).apply {
                text = h.text
                textSize = 14f
                setTextColor(INK)
                setLineSpacing(0f, 1.1f)
            })
        }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle(title)
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Close", null)
            .show()
    }

    /** A small heading with the ? button at its right, for cards that do not fold. */
    private fun cardHeader(label: String, items: List<Help>): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(this@WalkieActivity).apply {
            text = label
            textSize = 12f
            letterSpacing = 0.1f
            setTextColor(MUTED)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        addView(helpButton(label.lowercase().replaceFirstChar { it.uppercase() }, items))
    }

    /** A white rounded panel with a little shadow. */
    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(Color.WHITE, 16)
        elevation = dp(2).toFloat()
        setPadding(dp(14), dp(12), dp(14), dp(12))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) }
    }

    /**
     * A card with a heading and a ? button that opens its explanations. Tapping the heading folds or
     * unfolds the controls. Starts unfolded.
     */
    private fun section(title: String, help: List<Help>, vararg views: View): View {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        views.forEach {
            body.addView(it, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })
        }
        val header = TextView(this).apply {
            text = "\u25BC  $title"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ACCENT)
            setPadding(0, dp(4), 0, dp(4))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        header.setOnClickListener {
            val open = body.visibility != View.VISIBLE
            body.visibility = if (open) View.VISIBLE else View.GONE
            header.text = (if (open) "\u25BC  " else "\u25B6  ") + title
        }
        return card().apply {
            addView(LinearLayout(this@WalkieActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(header)
                addView(helpButton(title, help))
            })
            addView(body)
        }
    }

    private var pttColor = 0
    private var busyColor = 0

    /** Channel busy light and signal-strength meter. */
    private fun updateBusyAndSignal() {
        val busy: String
        val color: Int
        when {
            tx.isTalking() -> { busy = "TRANSMITTING as talker ${tx.tagSent}"; color = Color.rgb(30, 90, 200) }
            rx.isReceiving -> {
                val other = rx.otherTalker
                busy = "CHANNEL BUSY: talker ${rx.currentTalker} is talking" +
                    (if (other >= 0) "\n(talker $other is also talking and is being ignored)" else "")
                color = Color.rgb(200, 40, 40)
            }
            !rx.isListening -> { busy = "not listening, so busy or clear is unknown"; color = Color.GRAY }
            else -> { busy = "channel clear"; color = Color.rgb(30, 140, 60) }
        }
        busyView.text = busy
        if (color != busyColor) {
            busyColor = color
            busyView.background = rounded(color, 12)
        }

        val age = SystemClock.elapsedRealtime() - rx.lastRssiMs
        var text: String
        if (rx.lastRssiMs == 0L || age > 3000) {
            signalBar.progress = 0
            text = "signal: nothing heard in the last 3 s"
        } else {
            val dbm = rx.signalDbm
            signalBar.progress = ((dbm + 100) * 100 / 60).coerceIn(0, 100)
            val word = when {
                dbm >= -60 -> "strong"
                dbm >= -75 -> "good"
                dbm >= -85 -> "weak"
                else -> "very weak"
            }
            text = "signal: $dbm dBm ($word)"
        }
        if (rx.lastTxSummary.isNotEmpty()) text += "\nlast transmission: ${rx.lastTxSummary}"
        signalView.text = text
    }

    private fun say(msg: String) = WalkieCore.say(msg)

    private companion object {
        const val M_NONE = WalkieCore.TX_NONE
        const val M_HOLD = WalkieCore.TX_HOLD
        const val M_LOCK = WalkieCore.TX_LOCK
        const val M_FILE = WalkieCore.TX_FILE
        const val M_VOX = WalkieCore.TX_VOX
        val ACCENT = Color.rgb(27, 95, 196)
        val TONAL = Color.rgb(231, 238, 250)
        val PAGE = Color.rgb(241, 243, 246)
        val INK = Color.rgb(31, 41, 51)
        val MUTED = Color.rgb(107, 114, 128)
        const val REQ_AUDIO = 3
    }
}