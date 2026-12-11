package io.github.jpeg91.blota

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Keeps the app process alive (with a notification) while it listens, or runs hands-free, with the
 * screen off. The receiver, transmitter and hands-free mode live in WalkieCore; this service only
 * holds the foreground state (adding the microphone type when hands-free runs in the background)
 * and a CPU wake lock for as long as it runs.
 */
class ListenService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        WalkieCore.init(this)
        refresh()
        return START_NOT_STICKY
    }

    /** Rebuilds the notification and the foreground type for the current state, and holds the wake lock. */
    fun refresh() {
        val n = Notifs.foreground(this)
        val wantMic = WalkieCore.voxWanted && WalkieCore.backgroundVox
        try {
            when {
                Build.VERSION.SDK_INT >= 30 && wantMic -> startForeground(
                    Notifs.NOTIF_ID, n,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
                Build.VERSION.SDK_INT >= 29 -> startForeground(
                    Notifs.NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
                else -> startForeground(Notifs.NOTIF_ID, n)
            }
        } catch (e: Exception) {
            WalkieCore.say("background service: ${e.javaClass.simpleName}: ${e.message}")
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(Notifs.NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
                } else {
                    startForeground(Notifs.NOTIF_ID, n)
                }
            } catch (e2: Exception) {
                WalkieCore.say("background service could not start: ${e2.javaClass.simpleName}")
            }
        }
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "blota:listen").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        /** The running service, if any, so the app can refresh its notification without starting it again. */
        @Volatile
        var instance: ListenService? = null
            private set
    }
}
