package com.fa5.home

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Shared by the home screen and the background service, so the sound survives switching apps. */
object Hub {
    private var c: RedlineCtl? = null
    fun ctl(ctx: Context): RedlineCtl = c ?: RedlineCtl(ctx.applicationContext).also { c = it }

    fun soundOn(ctx: Context, on: Boolean) {
        val i = Intent(ctx, SoundService::class.java)
        if (on) ctx.startForegroundService(i) else { ctl(ctx).sound(false); ctx.stopService(i) }
    }
}

class SoundService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("sound", "Engine sound", NotificationManager.IMPORTANCE_LOW))
        val pi = PendingIntent.getService(this, 1, Intent(this, SoundService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, HomeActivity::class.java).putExtra("page", "sound"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(this, "sound").setSmallIcon(R.mipmap.ic_launcher).setContentTitle("Engine sound is on")
            .setContentIntent(open).setOngoing(true).addAction(Notification.Action.Builder(null, "STOP", pi).build()).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(7, n)
        if (i?.action == "stop") { Hub.ctl(this).sound(false); stopSelf(); return START_NOT_STICKY }
        Hub.ctl(this).sound(true)
        return START_NOT_STICKY
    }

    override fun onDestroy() { super.onDestroy(); Hub.ctl(this).sound(false) }
}
