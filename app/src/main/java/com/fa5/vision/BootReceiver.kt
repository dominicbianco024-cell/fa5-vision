package com.fa5.vision

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings

/** Opens FA5 Vision a few seconds after the head unit boots (if enabled and allowed). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val p = Prefs(ctx)
        if (!p.autoStart) return
        // Android 10+ only lets apps open themselves from the background with "Display over other apps".
        if (Build.VERSION.SDK_INT >= 29 && !Settings.canDrawOverlays(ctx)) return
        val pending = goAsync()
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) { }
            pending.finish()
        }, 6000)
    }
}
