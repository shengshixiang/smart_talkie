package com.smarttalkie

import android.app.AppOpsManager
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

/** Lives for one listening service. A screen-off event invalidates the gesture
 * even when the display has already woken again by the time it is delivered. */
internal class InteractionMonitor(
    private val context: Context,
    private val refresh: (screenOff: Boolean) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val ops = context.getSystemService(AppOpsManager::class.java)
    private val watcher = AppOpsManager.OnOpChangedListener { _, packageName ->
        if (packageName == context.packageName || packageName == null) main.post { refresh(false) }
    }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refresh(intent.action == Intent.ACTION_SCREEN_OFF)
        }
    }

    fun start() {
        ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        // Some ROMs restrict op monitoring. The runtime also checks on resume, hold and capture.
        runCatching {
            ops.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, context.packageName, watcher)
            ops.startWatchingMode(AppOpsManager.OPSTR_RECORD_AUDIO, context.packageName, watcher)
        }
    }

    fun stop() {
        context.unregisterReceiver(receiver)
        runCatching { ops.stopWatchingMode(watcher) }
        main.removeCallbacksAndMessages(null)
    }

    companion object {
        fun unlocked(context: Context): Boolean {
            val guard = context.getSystemService(KeyguardManager::class.java)
            return context.getSystemService(PowerManager::class.java).isInteractive &&
                !guard.isKeyguardLocked && !guard.isDeviceLocked
        }

        fun overlayAllowed(context: Context): Boolean =
            runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
    }
}
