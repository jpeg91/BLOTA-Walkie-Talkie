package com.example.blelab

import android.content.Context
import android.content.Intent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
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
        WalkieRx(adapter, handler, { m -> say(m) }) { s -> rxState = s }
    }

    private fun prefs() = appContext!!.getSharedPreferences("walkie", Context.MODE_PRIVATE)

    /** The "keep listening in the background" checkbox. */
    var backgroundListening: Boolean
        get() = prefs().getBoolean("background", false)
        set(v) {
            prefs().edit().putBoolean("background", v).apply()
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
