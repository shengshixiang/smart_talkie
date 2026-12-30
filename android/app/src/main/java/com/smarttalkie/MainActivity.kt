package com.smarttalkie

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val runtime get() = (application as TalkieApp).runtime
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.DEBUG) intent.getStringExtra("server_url")?.let(runtime::setServerInput)
        setContent { TalkieScreen(runtime) }
    }
    override fun onStart() { super.onStart(); runtime.activityVisible(true) }
    override fun onStop() { runtime.activityVisible(false); super.onStop() }
    override fun onResume() { super.onResume(); runtime.foreground(true) }
    override fun onPause() { runtime.foreground(false); super.onPause() }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        runtime.windowFocus(hasFocus)
    }
}

private val Ink = Color(0xFF20392F)
private val Green = Color(0xFF236746)
private val Muted = Color(0xFF586C62)
private val CanvasColor = Color(0xFFF4F5F0)
private val SoftGreen = Color(0xFFE9F1E8)
private val Amber = Color(0xFF805315)
private val Red = Color(0xFFAD3E35)
private val Blue = Color(0xFF245A87)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TalkieScreen(runtime: TalkieRuntime) {
    val state by runtime.state.collectAsStateWithLifecycle()
    val session = state.session
    val context = LocalContext.current
    var settings by rememberSaveable { mutableStateOf(false) }
    var overlaySettings by rememberSaveable { mutableStateOf(false) }
    val overlayPermission = rememberOverlaySettingsPermissions(runtime)
    LaunchedEffect(session) {
        if (session == null) { settings = false; overlaySettings = false }
    }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        runtime.permissionChanged()
        runtime.notice(if (it) "麦克风已允许，请重新按住说话" else "未允许麦克风，仍可收听家人")
    }
    val optional = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        runtime.refreshAudioRoute()
        if (Build.VERSION.SDK_INT >= 33 && it[Manifest.permission.POST_NOTIFICATIONS] == false)
            runtime.notice("通知未允许，可在系统设置中允许；系统仍会管理收听服务")
    }
    MaterialTheme(colorScheme = lightColorScheme(primary = Green, onPrimary = Color.White,
        background = CanvasColor, surface = Color.White, onSurface = Ink, onBackground = Ink)) {
        Surface(modifier = Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = CanvasColor) {
            Column(Modifier.safeDrawingPadding().fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (session == null) {
                    LoginForm(state, runtime)
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("OUR FAMILY", fontSize = 10.sp, letterSpacing = 2.sp, color = Muted)
                            Text("家庭频道", fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(onClick = { settings = true }, contentPadding = PaddingValues(8.dp), modifier = Modifier.size(48.dp)) {
                            Text("设置", fontSize = 12.sp)
                        }
                    }
                    Spacer(Modifier.height(22.dp))
                    ConnectionCard(state)
                    Members(state)
                    val listenerCount = state.members.count { it.id != session.userId && it.listening && it.ready }
                    val busyName = state.members.find { it.id == state.holderId }?.name ?: "家人"
                    val title = when {
                        state.transmitting -> if (state.secondsLeft <= 5) "还可说 ${state.secondsLeft} 秒" else "可以说话了"
                        state.requesting -> "正在申请话权"
                        !state.listening -> "先开启收听"
                        !state.connected -> "正在重连"
                        !state.mediaReady -> "语音通道连接中"
                        !state.focus -> "系统音频中断"
                        listenerCount == 0 -> "暂无家人收听"
                        state.holderId != null -> "$busyName 正在讲话"
                        else -> "频道空闲"
                    }
                    Text(title, Modifier.semantics { if (!state.transmitting || state.secondsLeft > 5) liveRegion = LiveRegionMode.Polite }, fontSize = 23.sp,
                        fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Text(when {
                        state.transmitting -> "松手即结束，本次最长 60 秒"
                        state.requesting -> "尚未开麦，松手即可取消"
                        state.holderId != null && state.receiving -> "正在接收家人的实时音频"
                        state.holderId != null -> "等待音频，连接状态不代表已听到声音"
                        else -> "按住 → 等待确认 → 振动后说话"
                    }, fontSize = 12.sp, color = Muted, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(22.dp))
                    PttButton(state, runtime)
                    Spacer(Modifier.height(20.dp))
                    if (!state.permission) {
                        TextButton(onClick = { microphone.launch(Manifest.permission.RECORD_AUDIO) }, modifier = Modifier.testTag("microphone_permission")) {
                            Text("允许麦克风后才能发言（收听无需授权）", fontSize = 12.sp)
                        }
                    }
                    if (state.requesting) TextButton(onClick = { runtime.release("CANCEL_BUTTON") }, modifier = Modifier.testTag("cancel_request")) { Text("取消本次申请") }
                    Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("收听家人", fontWeight = FontWeight.SemiBold)
                                Text(if (state.listening) "锁屏仅收听；桌面按钮可单独开启" else "需要你主动开启", fontSize = 11.sp, color = Muted)
                            }
                            Switch(state.listening, onCheckedChange = { enabled ->
                                if (enabled) {
                                    runtime.startListening()
                                    val permissions = buildList {
                                        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                                            add(Manifest.permission.POST_NOTIFICATIONS)
                                        if (Build.VERSION.SDK_INT >= 31 && ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                                            add(Manifest.permission.BLUETOOTH_CONNECT)
                                    }
                                    if (permissions.isNotEmpty()) optional.launch(permissions.toTypedArray())
                                } else runtime.stopListening()
                            }, modifier = Modifier.testTag("listen_switch").semantics { contentDescription = "收听家人" })
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    OverlaySettingsEntry(state.overlay, overlayPermission, onSettings = { overlaySettings = true })
                    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(state.route, fontSize = 11.sp, color = Muted)
                        Text(if (state.transmitting) "麦克风已开启" else "麦克风已关闭", fontSize = 11.sp, color = if (state.transmitting) Red else Muted)
                    }
                    Text(state.notice, Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(SoftGreen).padding(12.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 12.sp, color = Muted)
                    Spacer(Modifier.height(14.dp))
                    Text("不保存录音 · 一个固定家庭频道", fontSize = 10.sp, color = Muted)
                }
            }
            if (settings && session != null) AlertDialog(onDismissRequest = { settings = false },
                title = { Text("收听与隐私") }, text = { Column {
                    Text("当前账号：${session.displayName}")
                    Spacer(Modifier.height(12.dp))
                    Text("${session.server}\n\n默认扬声器，接入耳机后切换。切换应用、锁屏、来电或断线会停止当前发言；恢复后只收听。桌面按钮开启后，在允许显示的其他应用上需重新按住才能发言。\n\n不保存录音。家庭 VPS 是可信转发节点，能够接触语音内容。", fontSize = 13.sp)
                    TextButton(onClick = { settings = false; overlaySettings = true }) { Text("桌面悬浮按钮设置") }
                } }, confirmButton = { TextButton(onClick = { settings = false }) { Text("知道了") } },
                dismissButton = { TextButton(onClick = { settings = false; runtime.logout() }, modifier = Modifier.testTag("logout_button")) { Text("退出账号", color = Red) } })
            if (overlaySettings && session != null) OverlaySettingsDialog(
                options = state.overlay, permissions = overlayPermission,
                onOptionsChange = { runtime.updateOverlayOptions(it) },
                onResetPosition = runtime::resetOverlayPosition,
                onDismiss = { overlaySettings = false }
            )
        }
    }
}

@Composable
private fun LoginForm(state: TalkieState, runtime: TalkieRuntime) {
    var server by remember(state.serverInput) { mutableStateOf(state.serverInput) }
    var username by rememberSaveable { mutableStateOf("") }
    // Intentionally not saveable: passwords must never enter saved-instance state.
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    Spacer(Modifier.height(40.dp))
    Box(Modifier.size(94.dp).clip(RoundedCornerShape(30.dp)).background(Green), contentAlignment = Alignment.Center) {
        MicGlyph(Color.White)
    }
    Spacer(Modifier.height(28.dp))
    Text("SMART TALKIE", fontSize = 11.sp, letterSpacing = 2.sp, color = Muted)
    Text("和家人，连上线。", fontSize = 30.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
    Text("使用管理员给你的家庭账号\n每个账号同时支持一台手机", textAlign = TextAlign.Center, color = Muted,
        fontSize = 13.sp, modifier = Modifier.padding(vertical = 20.dp))
    OutlinedTextField(server, { server = it }, label = { Text("服务器完整地址") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth().testTag("server_url"))
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(username, { username = it }, label = { Text("家庭账号") }, singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("username"))
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(password, { password = it }, label = { Text("密码") }, singleLine = true,
        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = { TextButton(onClick = { showPassword = !showPassword }) { Text(if (showPassword) "隐藏" else "显示") } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth().testTag("password"))
    Spacer(Modifier.height(20.dp))
    Button(onClick = { runtime.login(server, username.trim(), password); password = "" },
        enabled = !state.loggingIn && state.retryAfterSeconds == 0 && username.isNotBlank() && password.isNotEmpty(), shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().height(52.dp).testTag("login_button")) {
        Text(if (state.loggingIn) "正在登录…" else if (state.retryAfterSeconds > 0) "请等待 ${state.retryAfterSeconds} 秒" else "登录家庭频道")
    }
    Text(state.notice, Modifier.padding(vertical = 18.dp).semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 12.sp, color = Muted)
    Text("没有注册入口，忘记密码请联系管理员。\n换手机登录会退出旧设备。", textAlign = TextAlign.Center, fontSize = 11.sp, color = Muted)
}

@Composable
private fun ConnectionCard(state: TalkieState) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = SoftGreen)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (state.connected) Green else Muted))
            Spacer(Modifier.width(12.dp))
            Column {
                Text(if (state.connected) "已连接 · ${state.members.size} 人在线" else if (state.listening) "正在连接家庭频道" else "收听未开启",
                    fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text(if (state.mediaReady) "信令与语音通道就绪" else if (state.connected) "信令已连接，语音通道建立中" else "主动开启后接收家人的实时声音",
                    fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 3.dp))
            }
        }
    }
}

@Composable
private fun Members(state: TalkieState) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 24.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        state.members.forEachIndexed { index, member ->
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.widthIn(min = 60.dp)) {
                Box(Modifier.size(48.dp).clip(CircleShape).background(listOf(SoftGreen, Color(0xFFEEEBF4), Color(0xFFF3ECDE))[index % 3]), contentAlignment = Alignment.Center) {
                    Text(member.name.take(1), fontSize = 19.sp)
                }
                Text(member.name + if (member.id == state.session?.userId) " · 我" else "", fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Text(if (member.listening && member.ready) "收听中" else "在线", fontSize = 10.sp, color = Muted)
            }
        }
        if (state.members.isEmpty()) Text("家人的在线状态会显示在这里", color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun PttButton(state: TalkieState, runtime: TalkieRuntime) {
    val enabled = state.canPress || state.requesting || state.transmitting
    val color = when { state.transmitting -> Red; state.requesting -> Amber; state.holderId != null -> Blue; enabled -> Green; else -> Muted }
    val background = when { state.transmitting -> Red; state.requesting -> Color(0xFFFFF2D6); state.holderId != null -> Color(0xFFE8F1FA); enabled -> Color(0xFFEAF0E5); else -> Color(0xFFEEF0ED) }
    val foreground = if (state.transmitting) Color.White else color
    val latestEnabled by rememberUpdatedState(state.canPress)
    val focus = remember(runtime) { FocusTransitions { runtime.release("KEYBOARD_FOCUS_LOST") } }
    var keyboardRequest by remember { mutableStateOf<String?>(null) }
    Box(Modifier.size(240.dp).border(1.dp, Color(0xFFDCE5D9), CircleShape), contentAlignment = Alignment.Center) {
        Column(Modifier.size(216.dp).clip(CircleShape).background(background).border(7.dp, color.copy(alpha = .12f), CircleShape)
            .testTag("ptt_button")
            .semantics {
                role = Role.Button
                contentDescription = "按住说话，获准并振动后开麦，松手结束"
                stateDescription = when { state.transmitting -> "正在发言"; state.requesting -> "等待授权，未开麦"; enabled -> "可申请话权"; else -> "当前无法发言" }
                if (!enabled) disabled()
            }
            .onFocusChanged { focus.update(it.isFocused) }
            .onKeyEvent { event ->
                if (event.key == Key.Escape) { runtime.release("ESCAPE"); true }
                else if (event.key == Key.Spacebar || event.key == Key.Enter || event.key == Key.DirectionCenter) {
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0 && latestEnabled) keyboardRequest = runtime.press()
                    if (event.type == KeyEventType.KeyUp) { keyboardRequest?.let { runtime.release("KEY_UP", it) }; keyboardRequest = null }
                    true
                } else false
            }.focusable(enabled)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val request = if (latestEnabled) runtime.press() else null
                    var reason = "POINTER_DISPOSED"
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val pointer = event.changes.find { it.id == down.id }
                            if (pointer == null) { reason = "POINTER_CANCEL"; break }
                            if (!pointer.pressed) { reason = "POINTER_UP"; pointer.consume(); break }
                            val p = pointer.position
                            if (pointer.isConsumed || p.x < 0 || p.y < 0 || p.x > size.width || p.y > size.height) {
                                reason = "POINTER_CANCEL"; break
                            }
                            pointer.consume()
                        }
                    } finally { if (request != null) runtime.release(reason, request) }
                }
            }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            MicGlyph(foreground)
            Spacer(Modifier.height(14.dp))
            Text(when { state.transmitting -> "松手结束"; state.requesting -> "等待确认"; else -> "按住说话" }, color = foreground, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
            Text(when { state.transmitting -> "${state.secondsLeft} 秒"; state.requesting -> "尚未采集声音"; !state.permission -> "需允许麦克风"; !state.listening -> "请先开启收听"; !enabled -> "请等待频道就绪"; else -> "振动后再开口" },
                color = foreground, fontSize = 11.sp, modifier = Modifier.padding(top = 5.dp))
        }
    }
}

@Composable
private fun MicGlyph(color: Color) {
    Canvas(Modifier.size(36.dp, 42.dp)) {
        val width = size.width; val height = size.height; val stroke = 2.dp.toPx()
        drawRoundRect(color, Offset(width * .34f, 0f), Size(width * .32f, height * .63f), CornerRadius(width * .16f), style = Stroke(stroke))
        drawArc(color, 0f, 180f, false, Offset(width * .15f, height * .23f), Size(width * .7f, height * .57f), style = Stroke(stroke, cap = StrokeCap.Round))
        drawLine(color, Offset(width * .5f, height * .8f), Offset(width * .5f, height * .98f), stroke, StrokeCap.Round)
        drawLine(color, Offset(width * .34f, height * .98f), Offset(width * .66f, height * .98f), stroke, StrokeCap.Round)
    }
}
