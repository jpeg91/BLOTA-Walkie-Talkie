package io.github.jpeg91.blota

import android.content.Context
import android.content.Intent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import java.util.Random

/**
 * Process-wide home of the walkie-talkie receiver, transmitter and hands-free mode, so they can
 * carry on after the screen is closed (see ListenService). The activity only displays and controls them.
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

    /**
     * The "keep listening in the background" checkbox. On by default (a stored choice wins). While it is on and
     * we are listening, the service runs, and it holds a CPU wake lock for as long as it runs.
     */
    var backgroundListening: Boolean
        get() = prefs().getBoolean("background", true)
        set(v) {
            prefs().edit().putBoolean("background", v).apply()
        }

    /** Lets hands-free (VOX) carry on with the screen off, using a microphone foreground service. Off by default. */
    var backgroundVox: Boolean
        get() = prefs().getBoolean("background_vox", false)
        set(v) {
            prefs().edit().putBoolean("background_vox", v).apply()
        }

    /** A reminder notification every 30 minutes while hands-free runs in the background. On by default. */
    var voxReminder: Boolean
        get() = prefs().getBoolean("vox_reminder", true)
        set(v) {
            prefs().edit().putBoolean("vox_reminder", v).apply()
        }

    /** Whether we have already asked for notification permission (Android 13 and newer). */
    var notificationAsked: Boolean
        get() = prefs().getBoolean("notif_asked", false)
        set(v) {
            prefs().edit().putBoolean("notif_asked", v).apply()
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

    // ---- transmitter and hands-free mode, kept here so hands-free can carry on with the screen closed

    const val TX_NONE = 0
    const val TX_HOLD = 1
    const val TX_LOCK = 2
    const val TX_FILE = 3
    const val TX_VOX = 4

    /** Which control owns the current transmission (TX_*). */
    @Volatile
    var txMode = TX_NONE

    /** The hands-free box is ticked. It always starts off in a new process. */
    @Volatile
    var voxWanted = false

    /** The walkie-talkie screen is showing. */
    @Volatile
    var uiVisible = false

    /** The screen can ask to be told the moment a transmission starts or ends. */
    @Volatile
    var txListener: (() -> Unit)? = null

    val tx: WalkieTx by lazy {
        WalkieTx(adapter, handler, { m -> say(m) }) {
            if (!tx.isTalking()) {
                txMode = TX_NONE
                if (ownTag >= 0) ownTagMs[ownTag] = SystemClock.elapsedRealtime() // do not reuse it straight away
                rx.muted = false
                if (voxWanted && voxMayRun()) startVox()
            }
            txListener?.invoke()
        }
    }

    val vox: VoxController by lazy {
        VoxController(
            handler,
            { txMode == TX_NONE && !tx.isTalking() && !rx.isReceiving && !rx.speakerActive },
            { src -> voxTriggered(src) },
            { m -> say(m) }
        )
    }

    /** Hands-free may use the microphone while the screen is showing, or when it is allowed in the background. */
    private fun voxMayRun() = uiVisible || backgroundVox

    /** A quiet check (no prompts) that we can transmit: Codec 2, permissions and Bluetooth. */
    fun readyToTransmit(): Boolean {
        val ctx = appContext ?: return false
        if (!Codec2Native.available) return false
        if (Build.VERSION.SDK_INT >= 23) {
            val need = if (Build.VERSION.SDK_INT >= 31) {
                arrayOf(android.Manifest.permission.BLUETOOTH_ADVERTISE, android.Manifest.permission.RECORD_AUDIO)
            } else {
                arrayOf(android.Manifest.permission.RECORD_AUDIO)
            }
            if (need.any { ctx.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) return false
        }
        return adapter.isEnabled
    }

    // ---- talker tags: a random tag for each transmission, chosen to avoid ones recently heard or used

    private val ownTagMs = LongArray(Blota.TAG_COUNT)
    private var ownTag = -1
    private val tagRandom = Random()
    private const val TAG_AVOID_MS = 30_000L

    /**
     * A random talker tag for a new transmission. It avoids tags heard on the channel or used by this
     * device in the last 30 seconds, so a new talker never looks like someone who has just finished.
     */
    private fun pickTalkerTag(): Int {
        val now = SystemClock.elapsedRealtime()
        fun lastUse(t: Int) = maxOf(rx.tagLastHeard(t), ownTagMs[t])
        val free = (0 until Blota.TAG_COUNT).filter { lastUse(it) == 0L || now - lastUse(it) > TAG_AVOID_MS }
        val tag = if (free.isNotEmpty()) {
            free[tagRandom.nextInt(free.size)]
        } else {
            (0 until Blota.TAG_COUNT).minByOrNull { lastUse(it) } ?: 0 // all busy: the one unheard for longest
        }
        ownTagMs[tag] = now
        ownTag = tag
        return tag
    }

    /** The talker tag of this device's current or latest transmission, or -1 if it has not transmitted. */
    val myTag: Int get() = ownTag

    /** Starts a transmission from the microphone (src == null) or a file; mode says which control owns it. */
    fun beginTx(mode: Int, src: FrameSource?, channel: Int): Boolean {
        if (!readyToTransmit()) {
            say("cannot transmit: check the permissions, Bluetooth and Codec 2")
            return false
        }
        if (talkLockout && rx.isReceiving) {
            say("channel busy: wait for the other person to finish")
            return false
        }
        if (mode != TX_VOX && vox.isRunning) vox.stop() // the transmitter needs the microphone
        rx.muted = true
        tx.talkerTag = pickTalkerTag()
        tx.modeIndex = qualityIndex
        tx.parallelSets = setsCount
        tx.interleave = setsInterleaved
        tx.micNoiseSuppress = micNoiseSuppress
        tx.micAutoGain = micAutoGain
        tx.micHighPass = micHighPass
        val ok = if (src == null) tx.start(channel) else tx.startWith(channel, src)
        if (ok) {
            txMode = mode
        } else {
            rx.muted = false
            if (voxWanted && voxMayRun()) startVox()
        }
        txListener?.invoke()
        return ok
    }

    fun endTx() {
        txMode = TX_NONE
        tx.stop()
        txListener?.invoke()
    }

    fun startVox() {
        vox.sensitivity = voxSensitivity
        vox.noiseSuppress = micNoiseSuppress
        vox.autoGain = micAutoGain
        vox.highPass = micHighPass
        vox.start()
    }

    /** The hands-free mode heard a voice: start sending it. */
    private fun voxTriggered(src: VoxSource) {
        if (txMode != TX_NONE || !beginTx(TX_VOX, src, rx.currentChannel)) src.finish()
    }

    /** Switches hands-free on. Returns false (and stays off) if we cannot transmit. */
    fun voxOn(context: Context): Boolean {
        if (!readyToTransmit()) {
            say("hands-free needs Codec 2, the permissions and Bluetooth on")
            return false
        }
        voxWanted = true
        say("VOX on: it will transmit whenever it hears you on channel ${rx.currentChannel}")
        if (txMode == TX_NONE) startVox()
        scheduleReminder()
        syncService(context)
        return true
    }

    fun voxOff(context: Context) {
        val was = voxWanted
        voxWanted = false
        vox.stop()
        cancelReminder()
        if (was) say("VOX off")
        syncService(context)
    }

    // ---- hands-free reminder: while it runs in the background, remind now and then that it is still on

    private const val REMINDER_MS = 30 * 60 * 1000L

    private val reminderRunnable = object : Runnable {
        override fun run() {
            val ctx = appContext ?: return
            if (!voxWanted) return
            if (voxReminder && backgroundVox && !uiVisible) Notifs.reminder(ctx)
            handler.postDelayed(this, REMINDER_MS)
        }
    }

    private fun scheduleReminder() {
        handler.removeCallbacks(reminderRunnable)
        handler.postDelayed(reminderRunnable, REMINDER_MS)
    }

    private fun cancelReminder() {
        handler.removeCallbacks(reminderRunnable)
        clearReminder()
    }

    /** Takes the reminder notification away (the screen calls this when it comes back). */
    fun clearReminder() {
        Notifs.cancelReminder(appContext)
    }

    // ---- the background service

    /** The service is needed while we listen with background listening on, or while hands-free may run with the screen off. */
    fun needsService(): Boolean = (backgroundListening && rx.isListening) || (backgroundVox && voxWanted)

    /** Starts, refreshes or stops the foreground service to match what is running. */
    fun syncService(context: Context) {
        val i = Intent(context, ListenService::class.java)
        if (needsService()) {
            val running = ListenService.instance
            if (running != null) {
                running.refresh() // already running: just update the notification and type
            } else if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        } else {
            context.stopService(i)
        }
    }

    /**
     * Quit for good: stops listening, hands-free, any transmission and the service, takes the
     * notifications away and ends the process, so nothing is left running.
     */
    fun quit(context: Context) {
        say("quitting")
        voxWanted = false
        handler.removeCallbacks(reminderRunnable)
        vox.stop()
        txMode = TX_NONE
        tx.stop()
        rx.muted = false
        rx.stop()
        context.stopService(Intent(context, ListenService::class.java))
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancelAll()
        // a moment for the transmitter to put its end packet on air, then end the process
        handler.postDelayed({ Process.killProcess(Process.myPid()) }, 800)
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
