package com.example.blelab

import android.content.Context
import android.content.Intent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Process-wide home of the walkie-talkie receiver, so listening can carry on after the
 * screen is closed (see ListenService). The activity only displays and controls it.
 */
internal object WalkieCore {
    private val handler = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private val logLines = ArrayDeque<String>()

    @Volatile
    var rxState = "not listening"

    fun init(context: Context) {
        if (appContext == null) appContext = context.applicationContext
    }

    val adapter: BluetoothAdapter
        get() = (appContext!!.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    val rx: WalkieRx by lazy {
        WalkieRx(adapter, handler, { m -> say(m) }) { s -> rxState = s }.also {
            it.beepLevel = beepAmplitude(beepPercent)
            it.holdMs = reorderHoldMs
            it.autoDelay = autoDelay
            it.smoothTiming = smoothTiming
            it.focusMode = focusMode
            it.audioManager = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }
    }

    private fun prefs() = appContext!!.getSharedPreferences("walkie", Context.MODE_PRIVATE)

    /** The "keep listening in the background" checkbox. */
    var backgroundListening: Boolean
        get() = prefs().getBoolean("background", false)
        set(v) {
            prefs().edit().putBoolean("background", v).apply()
        }

    /** Hold a CPU wake lock while listening in the background (reliable, but uses more battery). */
    var holdWakeLock: Boolean
        get() = prefs().getBoolean("wakelock", true)
        set(v) {
            prefs().edit().putBoolean("wakelock", v).apply()
        }

    /** Index into WalkieProtocol.MODES: the quality used when we transmit. */
    var qualityIndex: Int
        get() = prefs().getInt("quality", 1).coerceIn(0, WalkieProtocol.MODES.size - 1)
        set(v) {
            prefs().edit().putInt("quality", v).apply()
        }

    /** Index into SETS_LABELS: how packets are spread over advertising sets when we transmit. */
    var setsChoice: Int
        get() = prefs().getInt("sets_choice", 3).coerceIn(0, SETS_LABELS.size - 1)
        set(v) {
            prefs().edit().putInt("sets_choice", v).apply()
        }

    val SETS_LABELS = listOf(
        "Parallel sets: 1 (normal)",
        "Parallel sets: 2, every set sends each packet (redundant)",
        "Parallel sets: 3, every set sends each packet (redundant)",
        "Parallel sets: 2, interleaved (each set sends every other packet)",
        "Parallel sets: 3, interleaved (each set sends every third packet)"
    )
    private val SETS_COUNT = intArrayOf(1, 2, 3, 2, 3)

    val setsCount: Int get() = SETS_COUNT[setsChoice]

    val setsInterleaved: Boolean get() = setsChoice >= 3

    /** How long the receiver waits for a missing earlier packet before playing on (ms, 0 = off). */
    var reorderHoldMs: Int
        get() = prefs().getInt("reorder_ms", 100)
        set(v) {
            prefs().edit().putInt("reorder_ms", v).apply()
            rx.holdMs = v
        }

    val REORDER_CHOICES = listOf(0, 100, 150, 200, 250)

    /** Roger beep volume slider, 0 (silent) to 100. */
    var beepPercent: Int
        get() = prefs().getInt("beep", 45)
        set(v) {
            prefs().edit().putInt("beep", v).apply()
            rx.beepLevel = beepAmplitude(v)
        }

    private fun beepAmplitude(pct: Int): Int {
        val f = pct.coerceIn(0, 100) / 100.0
        return (10000 * f * f).toInt() // squared so the slider feels even
    }

    /** Start delay adapts to how the last transmissions played (the "Auto" choice in the delay list). */
    var autoDelay: Boolean
        get() = prefs().getBoolean("auto_delay", false)
        set(v) {
            prefs().edit().putBoolean("auto_delay", v).apply()
            rx.autoDelay = v
        }

    /** Stretch or squeeze received speech slightly to keep playback smooth. */
    var smoothTiming: Boolean
        get() = prefs().getBoolean("smooth_timing", false)
        set(v) {
            prefs().edit().putBoolean("smooth_timing", v).apply()
            rx.smoothTiming = v
        }

    /** Refuse to start talking while someone else is being received on the channel. */
    var talkLockout: Boolean
        get() = prefs().getBoolean("talk_lockout", false)
        set(v) {
            prefs().edit().putBoolean("talk_lockout", v).apply()
        }

    /** What happens to other apps' audio while a transmission plays: 0 leave alone, 1 duck, 2 pause. */
    var focusMode: Int
        get() = prefs().getInt("focus_mode", 0).coerceIn(0, 2)
        set(v) {
            prefs().edit().putInt("focus_mode", v).apply()
            rx.focusMode = v
        }

    /** Hands-free (VOX) trigger sensitivity: 0 low, 1 medium, 2 high. VOX itself always starts switched off. */
    var voxSensitivity: Int
        get() = prefs().getInt("vox_sens", 1).coerceIn(0, 2)
        set(v) {
            prefs().edit().putInt("vox_sens", v).apply()
        }

    /** Microphone clean-up used when we transmit. */
    var micNoiseSuppress: Boolean
        get() = prefs().getBoolean("mic_ns", false)
        set(v) {
            prefs().edit().putBoolean("mic_ns", v).apply()
        }

    var micAutoGain: Boolean
        get() = prefs().getBoolean("mic_agc", false)
        set(v) {
            prefs().edit().putBoolean("mic_agc", v).apply()
        }

    var micHighPass: Boolean
        get() = prefs().getBoolean("mic_hp", false)
        set(v) {
            prefs().edit().putBoolean("mic_hp", v).apply()
        }

    // ---- imported audio file (8 kHz mono), kept here so it survives the screen being recreated
    @Volatile
    var loadedPcm: ShortArray? = null

    @Volatile
    var loadedName: String = ""

    @Volatile
    var loadedUri: android.net.Uri? = null

    @Volatile
    var loopFile = false

    /**
     * Prepare imported files for the speech codec (proper low-pass before resampling, high-pass,
     * level matching, soft limiter). Takes effect when a file is decoded; changing it re-decodes the loaded file.
     */
    var enhanceFile: Boolean
        get() = prefs().getBoolean("enhance_file", false)
        set(v) {
            prefs().edit().putBoolean("enhance_file", v).apply()
        }

    /** Runs the foreground service exactly while we are listening with background listening on. */
    fun syncService(context: Context) {
        val i = Intent(context, ListenService::class.java)
        if (backgroundListening && rx.isListening) {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        } else {
            context.stopService(i)
        }
    }

    // ---- shared log lines (read by the activity on the main thread)
    fun say(msg: String) {
        handler.post {
            val t = SystemClock.elapsedRealtime() / 1000 % 10000
            logLines.addLast("[$t] $msg")
            while (logLines.size > 12) logLines.removeFirst()
        }
    }

    fun logText(): String = logLines.joinToString("\n")
}
