package com.smarttalkie

import kotlin.math.min

/** Pure presentation decisions; runtime remains the only owner of audio and floor state. */
internal data class TalkieLayout(
    val wide: Boolean,
    val tablet: Boolean,
    val compact: Boolean,
    val scroll: Boolean,
    val padding: Int,
    val avatar: Int,
    val pttLimit: Int,
) {
    companion object {
        fun of(width: Int, height: Int, fontScale: Float = 1f): TalkieLayout {
            val tablet = min(width, height) >= 600
            val wide = width > height && width >= 480 && width / fontScale >= 480
            val compact = !tablet && (width < 360 || height < 430)
            val scroll = if (wide) height < 232 * fontScale else height < 440 * fontScale
            return TalkieLayout(wide, tablet, compact, scroll,
                if (tablet) (width * if (wide) .06f else .1f).toInt() else if (compact) 16 else 24,
                if (tablet) 68 else if (compact && wide) 38 else if (compact || wide) 42 else 52,
                if (tablet) 348 else if (compact) 206 else if (wide) 228 else 248)
        }
    }
}

internal enum class TalkieMode(val label: String, val actionable: Boolean = false) {
    READY("按住说话", true), MICROPHONE("开启麦克风", true), MIC_UNAVAILABLE("麦克风不可用", true),
    OFF("开启收听", true), CONNECTING("连接中…"), RECONNECTING("正在重连"),
    ALONE("暂无人收听"), INTERRUPTED("声音已中断"), WAITING_AUDIO("等待语音"),
    REQUESTING("申请中…", true), TRANSMITTING("松手结束", true), RECEIVING("正在讲话")
}

internal data class TalkieUiInput(
    val listening: Boolean = false, val connected: Boolean = false,
    val mediaReady: Boolean = false, val reconnecting: Boolean = false,
    val permission: Boolean = false, val micUnavailable: Boolean = false,
    val focus: Boolean = true, val requesting: Boolean = false,
    val transmitting: Boolean = false, val receiving: Boolean = false,
    val holder: Boolean = false, val listeners: Int = 0,
)

internal fun talkieMode(input: TalkieUiInput): TalkieMode = with(input) {
    when {
        transmitting -> TalkieMode.TRANSMITTING
        requesting -> TalkieMode.REQUESTING
        !listening -> TalkieMode.OFF
        !connected || !mediaReady -> if (reconnecting) TalkieMode.RECONNECTING else TalkieMode.CONNECTING
        !focus -> TalkieMode.INTERRUPTED
        receiving -> TalkieMode.RECEIVING
        holder -> TalkieMode.WAITING_AUDIO
        !permission -> TalkieMode.MICROPHONE
        micUnavailable -> TalkieMode.MIC_UNAVAILABLE
        listeners == 0 -> TalkieMode.ALONE
        else -> TalkieMode.READY
    }
}

internal enum class MicrophoneAction { NONE, REQUEST, SETTINGS, RETRY }

internal enum class MainButtonAction { NONE, LISTEN, MICROPHONE, RETRY, HOLD }

internal fun mainButtonAction(mode: TalkieMode): MainButtonAction = when (mode) {
    TalkieMode.OFF -> MainButtonAction.LISTEN
    TalkieMode.MICROPHONE -> MainButtonAction.MICROPHONE
    TalkieMode.MIC_UNAVAILABLE -> MainButtonAction.RETRY
    TalkieMode.READY -> MainButtonAction.HOLD
    else -> MainButtonAction.NONE
}

/** An in-flight click cannot acquire a new meaning after a runtime state update. */
internal fun completeMainClick(start: TalkieMode, current: TalkieMode, releasedInside: Boolean, uninterrupted: Boolean = true): MainButtonAction =
    if (releasedInside && uninterrupted && start == current) mainButtonAction(start).takeUnless { it == MainButtonAction.HOLD } ?: MainButtonAction.NONE
    else MainButtonAction.NONE

internal fun insidePtt(x: Float, y: Float, width: Int, height: Int): Boolean =
    kotlin.math.hypot(x - width / 2f, y - height / 2f) <= min(width, height) / 2f

internal fun microphoneAction(granted: Boolean, askedBefore: Boolean, showRationale: Boolean,
    unavailable: Boolean = false): MicrophoneAction = when {
    granted -> if (unavailable) MicrophoneAction.RETRY else MicrophoneAction.NONE
    askedBefore && !showRationale -> MicrophoneAction.SETTINGS
    else -> MicrophoneAction.REQUEST
}

internal fun connectionLabel(listening: Boolean, connected: Boolean, mediaReady: Boolean, reconnecting: Boolean): String = when {
    !listening -> "未收听"
    (!connected || !mediaReady) && reconnecting -> "离线"
    !connected || !mediaReady -> "连接中"
    else -> "已连接"
}

/** Ordinary connection guidance is already represented by the central button. */
internal fun conciseNotice(message: String): String? = when {
    message.isBlank() -> null
    message in setOf("先开启收听，与家人连上线", "收听中，按住大按钮说话", "正在登录…", "登录成功，请主动开启收听",
        "正在连接家庭频道…", "收听已停止", "已退出当前账号") -> null
    message.contains("未允许麦克风") || message.contains("未允许仍可收听") -> "麦克风未开启，仍可收听"
    message.contains("麦克风已允许") -> "已授权，请重新按住说话"
    message.contains("麦克风无法启动") -> "麦克风不可用，点击重试"
    message.contains("未允许悬浮权限") -> "悬浮权限未开启，仍可收听"
    message.contains("无法打开系统悬浮权限") -> "无法打开悬浮权限设置，请稍后重试"
    message.contains("已取消开启桌面悬浮按钮") -> "已取消开启，仍可收听"
    message.contains("已满 60 秒") -> "已满 60 秒"
    else -> message
}
