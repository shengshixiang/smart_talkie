package com.smarttalkie

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/** No boot receiver and no sticky restart: listening always begins with an explicit user action. */
class ListeningService : Service() {
    private val runtime get() = (application as TalkieApp).runtime
    private var capturing = false
    var overlayArmed = false
        private set
    private val monitor by lazy { InteractionMonitor(this, runtime::interactionChanged) }
    private var wakeLock: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private val renewLock = object : Runnable {
        override fun run() {
            if (runtime.state.value.listening) {
                wakeLock?.acquire(35 * 60 * 1000L)
                handler.postDelayed(this, 15 * 60 * 1000L)
            }
        }
    }
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "家庭频道收听", NotificationManager.IMPORTANCE_LOW))
        runtime.service = this
        monitor.start()
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { runtime.stopListening(); stopSelf(); return START_NOT_STICKY }
        if (runtime.state.value.listening) return START_NOT_STICKY
        ServiceCompat.startForeground(this, 10, notification(false, false), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SmartTalkie:Listening").apply {
            setReferenceCounted(false); acquire(35 * 60 * 1000L)
        }
        runtime.serviceStarted()
        handler.postDelayed(renewLock, 15 * 60 * 1000L)
        return START_NOT_STICKY
    }
    /** Declare the microphone type while the user is still in the Activity.
     * This only prepares the service. AudioRecord is owned by the floor machine. */
    fun armOverlay(enabled: Boolean) = update(enabled, capturing)
    fun microphone(enabled: Boolean) = update(overlayArmed, enabled)

    private fun update(armed: Boolean, mic: Boolean): Boolean {
        if (capturing == mic && overlayArmed == armed) return true
        val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
            if ((armed || mic) && Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        val status = notification(mic, armed)
        if ((overlayArmed || capturing) != (armed || mic)) {
            // Do not attempt a new microphone service promotion from a background gesture.
            if (!runCatching { ServiceCompat.startForeground(this, 10, status, types) }.isSuccess) return false
        } else {
            val manager = getSystemService(NotificationManager::class.java)
            if (manager.areNotificationsEnabled()) runCatching { manager.notify(10, status) }
        }
        overlayArmed = armed
        capturing = mic
        return true
    }
    private fun notification(mic: Boolean, armed: Boolean): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, ListeningService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle(if (mic) "家庭对讲机 · 正在发言" else "家庭对讲机 · 收听已开启")
            .setContentText(when {
                mic -> "松手即停，锁屏后只能收听"
                armed -> "悬浮按钮已开启，按住获准后才开麦"
                else -> "锁屏仅收听，回复请回到应用"
            })
            .setContentIntent(open).setOngoing(true).setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(android.R.drawable.ic_media_pause, "停止收听", stop).build()
    }
    override fun onDestroy() {
        handler.removeCallbacks(renewLock)
        monitor.stop()
        if (runtime.state.value.listening) runtime.shutdownListening()
        runtime.service = null
        wakeLock?.let { if (it.isHeld) it.release() }; wakeLock = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
    companion object { private const val CHANNEL = "talkie-listening"; private const val STOP = "com.smarttalkie.STOP" }
}
