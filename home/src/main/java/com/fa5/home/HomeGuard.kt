package com.fa5.home

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * These head units hard-wire the Home button to the factory launcher. This watches for the
 * factory launcher coming on screen and swaps FA5 Home in right away.
 */
class HomeGuard : AccessibilityService() {
    private var homes: Set<String> = emptySet()

    override fun onServiceConnected() {
        homes = try {
            packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
                .map { it.activityInfo.packageName }
                .filter { it != packageName && it != "com.android.settings" }.toSet()
        } catch (e: Exception) { emptySet() }
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e == null || e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = e.packageName?.toString() ?: return
        if (pkg !in homes) return
        val sp = getSharedPreferences("home", MODE_PRIVATE)
        if (System.currentTimeMillis() < sp.getLong("pauseUntil", 0L)) return
        try { startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
    }

    override fun onInterrupt() {}
}
