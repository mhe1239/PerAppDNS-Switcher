package io.github.mhe1239.dnsswitcher

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent

const val KEY_MODE = "private_dns_mode"
const val KEY_SPECIFIER = "private_dns_specifier"

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    fun targets(c: Context): Set<String> = sp(c).getStringSet("targets", null) ?: emptySet()
    fun setTargets(c: Context, targets: Set<String>) = sp(c).edit().putStringSet("targets", targets).apply()
    fun defaultMode(c: Context): String = sp(c).getString("defaultMode", null) ?: MODE_HOSTNAME
    fun setDefaultMode(c: Context, mode: String) = sp(c).edit().putString("defaultMode", mode).apply()
    fun targetMode(c: Context): String = sp(c).getString("targetMode", null) ?: MODE_AUTO
    fun setTargetMode(c: Context, mode: String) = sp(c).edit().putString("targetMode", mode).apply()
}

/** Sets Private DNS to the target mode while a checked app is in front, to the default mode otherwise. */
class SwitchService : AccessibilityService() {
    private var foreground = ""

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> apply("")
                // Without a lock screen, or before it kicks in, turning the screen on is the only signal.
                Intent.ACTION_SCREEN_ON -> if (!getSystemService(KeyguardManager::class.java).isKeyguardLocked) apply(foreground)
                Intent.ACTION_USER_PRESENT -> apply(foreground)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        registerReceiver(screenReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        })
    }

    override fun onDestroy() {
        unregisterReceiver(screenReceiver)
        super.onDestroy()
    }

    // A killed process never reaches onUnbind, so the target mode may still be set from the last run.
    override fun onServiceConnected() = apply("")

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: return
        // Keyboards, toasts and system popups fire this event too; only an activity means an app switch.
        if (!isActivity(pkg, cls)) return
        foreground = pkg
        if (getSystemService(PowerManager::class.java).isInteractive) apply(pkg)
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        apply("") // service turned off: go back to the default mode
        return super.onUnbind(intent)
    }

    private fun isActivity(pkg: String, cls: String) = try {
        packageManager.getActivityInfo(ComponentName(pkg, cls), 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    private fun apply(pkg: String) {
        val cr = contentResolver
        val mode = desiredMode(
            pkg, Prefs.targets(this), Settings.Global.getString(cr, KEY_SPECIFIER),
            Prefs.defaultMode(this), Prefs.targetMode(this),
        ) ?: return
        if (Settings.Global.getString(cr, KEY_MODE) == mode) return
        try {
            Settings.Global.putString(cr, KEY_MODE, mode)
        } catch (e: SecurityException) {
            Log.w("DnsSwitcher", "WRITE_SECURE_SETTINGS not granted", e)
        }
    }
}
