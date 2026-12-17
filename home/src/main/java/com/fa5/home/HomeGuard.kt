package com.fa5.home

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.PackageManager
import android.view.accessibility.AccessibilityEvent

/**
 * These head units hard-wire the Home button to the factory launcher. This watches for the
 * factory launcher coming on screen and swaps FA5 Home in right away. If it can't tell which
 * app the factory launcher is, "teach" mode learns it from the next Home press.
 */
class HomeGuard : AccessibilityService() {
    private var homes: Set<String> = emptySet()
    private val skip = setOf("com.android.systemui", "com.android.settings", "android")

    override fun onServiceConnected() {
        val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val found = HashSet<String>()
        for (flags in intArrayOf(0, PackageManager.MATCH_ALL, PackageManager.MATCH_DEFAULT_ONLY)) try {
            for (r in packageManager.queryIntentActivities(q, flags)) found.add(r.activityInfo.packageName)
        } catch (_: Exception) { }
        homes = found.filter { it != packageName && it !in skip }.toSet()
        getSharedPreferences("home", MODE_PRIVATE).edit().putString("guardHomes", homes.joinToString(",")).putLong("guardUp", System.currentTimeMillis()).apply()
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e == null || e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = e.packageName?.toString() ?: return
        if (pkg == packageName || pkg in skip) return
        val sp = getSharedPreferences("home", MODE_PRIVATE)
        val now = System.currentTimeMillis()
        var taught = sp.getString("taught", "") ?: ""
        if (now < sp.getLong("learnUntil", 0L)) {
            taught = pkg
            sp.edit().putString("taught", pkg).putLong("learnUntil", 0L).apply()
        }
        if (pkg !in homes && pkg != taught) return
        if (now < sp.getLong("pauseUntil", 0L)) return
        try { startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
    }

    override fun onInterrupt() {}
}
