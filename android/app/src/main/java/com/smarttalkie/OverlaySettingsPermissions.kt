package com.smarttalkie

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Only an explicit switch action owns an attempt; an ordinary resume never starts one. */
internal class OverlaySettingsPermissions(private val context: Context, private val runtime: TalkieRuntime) {
    private enum class Step { NONE, MICROPHONE, OVERLAY }
    private var step by mutableStateOf(Step.NONE)
    private var requestingSession: Session? = null
    private var displayedSession = runtime.state.value.session
    private var overlaySettingsLeftApp = false
    val pending: Boolean get() = step != Step.NONE
    var message by mutableStateOf("")
        private set
    var enable: () -> Unit = {}
        internal set

    private fun microphoneAllowed() = ContextCompat.checkSelfPermission(context,
        Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun overlayAllowed() = Settings.canDrawOverlays(context)
    private fun sameSession() = requestingSession != null && requestingSession == runtime.state.value.session

    fun begin(requestMicrophone: () -> Unit, requestOverlay: () -> Unit) {
        if (pending || runtime.state.value.session == null || runtime.state.value.overlay.enabled) return
        requestingSession = runtime.state.value.session
        message = ""
        if (microphoneAllowed()) requestOverlayIfNeeded(requestOverlay)
        else {
            step = Step.MICROPHONE
            message = "请允许麦克风；未允许仍可收听家人。"
            runCatching(requestMicrophone).onFailure { fail("无法打开麦克风授权，请稍后主动重试；仍可收听家人。") }
        }
    }

    fun microphoneResult(granted: Boolean, requestOverlay: () -> Unit) {
        runtime.permissionChanged()
        if (step != Step.MICROPHONE) return
        if (!sameSession()) { cancel(); return }
        if (!granted || !microphoneAllowed()) {
            fail("未允许麦克风，桌面悬浮按钮保持关闭；仍可收听家人。若系统不再询问，可到系统应用权限中允许后主动重试。")
        } else requestOverlayIfNeeded(requestOverlay)
    }

    private fun requestOverlayIfNeeded(requestOverlay: () -> Unit) {
        if (!sameSession()) { cancel(); return }
        step = Step.OVERLAY
        overlaySettingsLeftApp = false
        if (overlayAllowed()) finishOverlayRequest()
        else {
            message = "请在系统设置中允许“显示在其他应用上层”，然后返回；取消会保持关闭。"
            runCatching(requestOverlay).onFailure {
                fail("无法打开系统悬浮权限设置，桌面按钮保持关闭；可在系统应用设置中允许“显示在其他应用上层”后主动重试。")
            }
        }
    }

    fun finishOverlayRequest() {
        runtime.permissionChanged()
        if (step != Step.OVERLAY) return
        if (!sameSession()) { cancel(); return }
        when {
            !microphoneAllowed() -> fail("麦克风权限未允许，桌面按钮保持关闭；仍可收听家人。")
            !overlayAllowed() -> fail("未允许悬浮权限或已取消，桌面按钮保持关闭；仍可收听家人，可稍后主动重试。")
            else -> {
                clearAttempt()
                runtime.setOverlayEnabled(true)
                // Success is rendered from state.overlay.enabled, never cached across an external close.
                message = ""
            }
        }
    }

    fun sessionChanged() {
        if (displayedSession != runtime.state.value.session) {
            clearAttempt()
            message = ""
            displayedSession = runtime.state.value.session
        }
    }

    fun lifecycleChanged(event: Lifecycle.Event) {
        if (step != Step.OVERLAY) return
        when (event) {
            Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> overlaySettingsLeftApp = true
            Lifecycle.Event.ON_RESUME -> if (overlaySettingsLeftApp) finishOverlayRequest()
            else -> Unit
        }
    }

    fun disable() {
        clearAttempt()
        runtime.setOverlayEnabled(false)
        message = ""
    }

    fun cancel() {
        clearAttempt()
        message = "已取消开启桌面悬浮按钮，收听保持原状。"
    }

    private fun clearAttempt() { step = Step.NONE; requestingSession = null; overlaySettingsLeftApp = false }
    private fun fail(reason: String) {
        clearAttempt()
        message = reason
        runtime.notice(reason)
    }
}

@Composable
internal fun rememberOverlaySettingsPermissions(runtime: TalkieRuntime): OverlaySettingsPermissions {
    val context = LocalContext.current
    // A recreated screen intentionally drops unfinished intent. Late results cannot enable it.
    val permissions = remember(context, runtime) { OverlaySettingsPermissions(context, runtime) }
    val overlay = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // Settings returns RESULT_CANCELED even after a grant on some Android versions.
        permissions.finishOverlayRequest()
    }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissions.microphoneResult(granted) {
            overlay.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
        }
    }
    permissions.enable = {
        permissions.begin(
            requestMicrophone = { microphone.launch(Manifest.permission.RECORD_AUDIO) },
            requestOverlay = { overlay.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))) }
        )
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, permissions) {
        val observer = LifecycleEventObserver { _, event ->
            // Recheck the real grant on return, including OEM settings that do not give a useful result.
            permissions.lifecycleChanged(event)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val state by runtime.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.session) { permissions.sessionChanged() }
    return permissions
}
