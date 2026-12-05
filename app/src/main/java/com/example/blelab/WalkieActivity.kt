package com.example.blelab

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import android.widget.Spinner
import android.widget.TextView

/**
 * The walkie-talkie. Hold the big button to talk; everyone listening on the same channel hears you.
 * Nothing is paired, nothing goes through a server, and there is no way to tell who is talking.
 */
@SuppressLint("MissingPermission", "ClickableViewAccessibility")
class WalkieActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val adapter: BluetoothAdapter by lazy {
        (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    }

    private lateinit var statusView: TextView
    private lateinit var channelView: TextView
    private lateinit var statsView: TextView
    private lateinit var logView: TextView
    private lateinit var pttButton: Button
    private lateinit var listenButton: Button

    private var channel = 1
    private var rxState = "not listening"
    private val jitterChoices = listOf(0, 100, 200, 300, 400)
    private val logLines = ArrayDeque<String>()

    private val rx by lazy {
        WalkieRx(adapter, handler, this::say) { s -> rxState = s }
    }

    private val tx by lazy {
        WalkieTx(adapter, handler, this::say) {
            rx.muted = false
            pttButton.text = "HOLD TO TALK"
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
                    MotionEvent.ACTION_DOWN -> startTalk()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> stopTalk()
                }
                true
            }
        }

        listenButton = button("Stop listening") { toggleListening() }

        val jitterSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@WalkieActivity,
                android.R.layout.simple_spinner_dropdown_item,
                jitterChoices.map { "$it ms start delay" }
            )
            setSelection(2)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    rx.jitterMs = jitterChoices[pos]
                }

                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }
        val fillBox = CheckBox(this).apply {
            text = "fill dropouts with the previous audio (instead of silence)"
            setOnCheckedChangeListener { _, checked -> rx.fillWithPrevious = checked }
        }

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
        root.addView(listenButton)
        root.addView(jitterSpinner)
        root.addView(fillBox)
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
            startListening()
        } else {
            requestPerms()
        }
    }

    override fun onDestroy() {
        tx.stop()
        rx.stop()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        if (hasPerms() && Codec2Native.available) startListening()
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
        if (!adapter.isEnabled) {
            say("Bluetooth is off")
            return false
        }
        return true
    }

    // ------------------------------------------------------------ actions

    private fun startListening() {
        if (!ready()) return
        rx.currentChannel = channel
        if (rx.start()) listenButton.text = "Stop listening"
    }

    private fun toggleListening() {
        if (rx.isListening) {
            rx.stop()
            listenButton.text = "Start listening"
        } else {
            startListening()
        }
    }

    private fun changeChannel(delta: Int) {
        channel = (channel + delta).coerceIn(0, WalkieProtocol.MAX_CHANNEL)
        updateChannelLabel()
        rx.setChannel(channel)
    }

    private fun updateChannelLabel() {
        channelView.text = channel.toString()
    }

    private fun startTalk() {
        if (!ready()) return
        rx.muted = true
        if (tx.start(channel)) {
            pttButton.text = "TRANSMITTING"
        } else {
            rx.muted = false
        }
    }

    private fun stopTalk() {
        tx.stop()
    }

    // ------------------------------------------------------------ status

    private fun refreshUi() {
        statusView.text = if (tx.isTalking()) "TRANSMITTING on channel $channel" else rxState
        statsView.text = "sent packets:     ${tx.packetsSent}\n" +
            "received packets: ${rx.received}\n" +
            "missed (est.):    ${rx.lostEstimate}\n" +
            "repeats dropped:  ${rx.repeats}\n" +
            "last signal:      ${rx.lastRssi} dBm"
    }

    private fun say(msg: String) {
        handler.post {
            val t = SystemClock.elapsedRealtime() / 1000 % 10000
            logLines.addLast("[$t] $msg")
            while (logLines.size > 12) logLines.removeFirst()
            logView.text = logLines.joinToString("\n")
        }
    }
}
