package io.github.jpeg91.blota

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/** The notifications the app shows: the ongoing one while it runs in the background, and the hands-free reminder. */
internal object Notifs {
    const val ACTION_QUIT = "io.github.jpeg91.blota.QUIT"
    const val ACTION_VOX_OFF = "io.github.jpeg91.blota.VOX_OFF"
    const val NOTIF_ID = 1
    private const val REMINDER_ID = 2
    private const val CHANNEL_LISTEN = "listen"
    private const val CHANNEL_REMIND = "remind"

    private fun manager(ctx: Context) = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun ensureChannels(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = manager(ctx)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_LISTEN, "Listening", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_REMIND, "Hands-free reminder", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun flags() = PendingIntent.FLAG_UPDATE_CURRENT or
        (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)

    private fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0,
        Intent(ctx, WalkieActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        flags()
    )

    private fun action(ctx: Context, name: String, code: Int): PendingIntent = PendingIntent.getBroadcast(
        ctx, code, Intent(ctx, NotifActionReceiver::class.java).setAction(name), flags()
    )

    @Suppress("DEPRECATION")
    private fun builder(ctx: Context, channel: String): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, channel) else Notification.Builder(ctx)

    /** The ongoing notification that goes with the background service. */
    @Suppress("DEPRECATION")
    fun foreground(ctx: Context): Notification {
        ensureChannels(ctx)
        val ch = WalkieCore.rx.currentChannel
        val voxInBackground = WalkieCore.voxWanted && WalkieCore.backgroundVox
        val listening = WalkieCore.rx.isListening
        val text = when {
            listening && voxInBackground -> "Listening on channel $ch. Hands-free is on."
            voxInBackground -> "Hands-free is on, sending on channel $ch."
            else -> "Listening on channel $ch"
        }
        val b = builder(ctx, CHANNEL_LISTEN)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("BLOTA Walkie-Talkie")
            .setContentText(text)
            .setContentIntent(openApp(ctx))
            .setOngoing(true)
        if (voxInBackground) {
            b.addAction(android.R.drawable.ic_btn_speak_now, "Hands-free off", action(ctx, ACTION_VOX_OFF, 11))
        }
        b.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Quit", action(ctx, ACTION_QUIT, 10))
        return b.build()
    }

    /** The periodic "hands-free is still on" reminder. */
    @Suppress("DEPRECATION")
    fun reminder(ctx: Context) {
        ensureChannels(ctx)
        val ch = WalkieCore.rx.currentChannel
        val n = builder(ctx, CHANNEL_REMIND)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Hands-free is still on")
            .setContentText("Anything it hears is sent to everyone listening on channel $ch.")
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .addAction(android.R.drawable.ic_btn_speak_now, "Hands-free off", action(ctx, ACTION_VOX_OFF, 11))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Quit", action(ctx, ACTION_QUIT, 10))
            .build()
        manager(ctx).notify(REMINDER_ID, n)
    }

    fun cancelReminder(ctx: Context?) {
        if (ctx != null) manager(ctx).cancel(REMINDER_ID)
    }
}

/** Handles the buttons on the notifications. */
class NotifActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        WalkieCore.init(context)
        when (intent.action) {
            Notifs.ACTION_QUIT -> WalkieCore.quit(context)
            Notifs.ACTION_VOX_OFF -> WalkieCore.voxOff(context)
        }
    }
}
