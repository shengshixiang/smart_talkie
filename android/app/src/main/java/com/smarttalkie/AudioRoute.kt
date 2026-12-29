package com.smarttalkie

import android.content.Context
import android.media.*
import android.os.Build
import android.os.Handler
import android.os.Looper

@Suppress("DEPRECATION") // API 29–30 require the legacy speaker/SCO routing APIs.
class AudioRoute(context: Context, private val focusChanged: (Boolean) -> Unit, private val routeChanged: (String) -> Unit) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var active = false
    private var previousMode = AudioManager.MODE_NORMAL
    private var previousSpeaker = false
    private var startedSco = false
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAcceptsDelayedFocusGain(true)
        .setOnAudioFocusChangeListener({ change -> focusChanged(change == AudioManager.AUDIOFOCUS_GAIN) }, handler).build()
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) { route() }
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) { route() }
    }
    fun start() {
        if (active) return
        active = true; previousMode = manager.mode; previousSpeaker = manager.isSpeakerphoneOn
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        manager.registerAudioDeviceCallback(devices, handler)
        route()
        focusChanged(manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    }
    fun refresh() { route() }
    private fun route() {
        if (!active) return
        runCatching {
            val outputs = if (Build.VERSION.SDK_INT >= 31) manager.availableCommunicationDevices
                else manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
            val headset = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET) }
                ?: outputs.firstOrNull { it.type in setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET) }
            val target = headset ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            if (Build.VERSION.SDK_INT >= 31 && target != null) {
                if (!manager.setCommunicationDevice(target)) { routeChanged("系统音频路由"); return }
            } else {
                if (headset?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO && !manager.isBluetoothScoOn) {
                    manager.startBluetoothSco(); manager.isBluetoothScoOn = true; startedSco = true
                } else if (headset?.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO && startedSco) {
                    manager.stopBluetoothSco(); manager.isBluetoothScoOn = false; startedSco = false
                }
                manager.isSpeakerphoneOn = headset == null
            }
            routeChanged(if (headset != null) "耳机" else "扬声器")
        }.onFailure { routeChanged("系统音频路由") }
    }
    fun stop() {
        if (!active) return
        active = false
        manager.abandonAudioFocusRequest(focus)
        manager.unregisterAudioDeviceCallback(devices)
        if (Build.VERSION.SDK_INT >= 31) manager.clearCommunicationDevice()
        if (startedSco) { manager.stopBluetoothSco(); manager.isBluetoothScoOn = false; startedSco = false }
        manager.isSpeakerphoneOn = previousSpeaker
        manager.mode = previousMode
        focusChanged(false)
    }
}
