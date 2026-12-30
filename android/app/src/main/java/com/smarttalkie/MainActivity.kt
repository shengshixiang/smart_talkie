package com.smarttalkie

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlin.math.min

class MainActivity : ComponentActivity() {
    private val runtime get() = (application as TalkieApp).runtime
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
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

private enum class Panel { SETTINGS, OVERLAY, MEMBERS, ADVANCED }

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TalkieScreen(runtime: TalkieRuntime) {
    val state by runtime.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var panel by rememberSaveable { mutableStateOf<Panel?>(null) }
    var logout by rememberSaveable { mutableStateOf(false) }
    var blockedMicrophone by rememberSaveable { mutableStateOf(false) }
    var server by rememberSaveable(state.serverInput) { mutableStateOf(state.serverInput) }
    val overlayPermission = rememberOverlaySettingsPermissions(runtime)
    val permissionPrefs = remember(context) { context.getSharedPreferences("ui_permissions", 0) }
    var permissionSession by remember { mutableStateOf<Session?>(null) }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        runtime.permissionChanged()
        if (permissionSession != null && runtime.state.value.session == permissionSession) {
            runtime.notice(if (granted) "麦克风已允许，请重新按住说话" else "未允许麦克风，仍可收听家人")
            if (!granted && (context as? ComponentActivity)?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) != true)
                blockedMicrophone = true
        }
        permissionSession = null
    }
    val appSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { runtime.permissionChanged() }
    val requestMicrophone: () -> Unit = {
        runtime.release("MICROPHONE_ACTION")
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        when (microphoneAction(granted, permissionPrefs.getBoolean("microphone_asked", false),
            (context as? ComponentActivity)?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == true, state.micUnavailable)) {
            MicrophoneAction.SETTINGS -> blockedMicrophone = true
            MicrophoneAction.REQUEST -> {
                permissionPrefs.edit().putBoolean("microphone_asked", true).apply()
                permissionSession = state.session
                microphone.launch(Manifest.permission.RECORD_AUDIO)
            }
            MicrophoneAction.RETRY -> runtime.retryMicrophone()
            MicrophoneAction.NONE -> runtime.permissionChanged()
        }
    }
    val optional = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        runtime.refreshAudioRoute()
        if (Build.VERSION.SDK_INT >= 33 && it[Manifest.permission.POST_NOTIFICATIONS] == false) runtime.notice("通知未允许，可在系统设置中开启")
    }
    val listen: () -> Unit = {
        if (state.listening) runtime.stopListening() else {
            runtime.startListening()
            val permissions = buildList {
                if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) add(Manifest.permission.POST_NOTIFICATIONS)
                if (Build.VERSION.SDK_INT >= 31 && ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (permissions.isNotEmpty()) optional.launch(permissions.toTypedArray())
        }
    }
    val open: (Panel) -> Unit = { runtime.release("OPEN_PANEL"); panel = it }
    var displayedSession by remember { mutableStateOf(state.session) }
    LaunchedEffect(state.session) {
        if (displayedSession != state.session) {
            panel = null; logout = false; blockedMicrophone = false
            displayedSession = state.session
        }
    }
    LaunchedEffect(overlayPermission.microphoneBlocked, overlayPermission.message) {
        if (overlayPermission.microphoneBlocked && panel != Panel.OVERLAY) open(Panel.OVERLAY)
    }
    var visibleNotice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.notice) {
        visibleNotice = conciseNotice(state.notice)
        if (visibleNotice != null) { delay(4500); visibleNotice = null }
    }
    TalkieTheme {
        Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.background) {
            // Keep orientation decisions independent of the software keyboard.
            // LoginForm consumes the IME insets locally without replacing focused fields.
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val layout = TalkieLayout.of(maxWidth.value.toInt(), maxHeight.value.toInt(), LocalDensity.current.fontScale)
                    if (state.session == null) LoginForm(state, runtime, server, layout) { open(Panel.ADVANCED) }
                    else Home(state, runtime, layout, listen, requestMicrophone, overlayPermission,
                        onSettings = { open(Panel.SETTINGS) }, onMembers = { open(Panel.MEMBERS) }, modal = panel != null || logout || blockedMicrophone)
                }
                if (state.session != null && visibleNotice != null && panel == null) Surface(
                    color = MaterialTheme.colorScheme.onBackground, contentColor = MaterialTheme.colorScheme.background, shape = RoundedCornerShape(22.dp),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp).widthIn(max = 480.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
                    Text(visibleNotice!!, Modifier.padding(horizontal = 18.dp, vertical = 12.dp), fontSize = 14.sp, textAlign = TextAlign.Center)
                }
            }
            when (panel) {
                Panel.ADVANCED -> AdvancedServer(server, onSave = { server = it; panel = null }, onDismiss = { panel = null })
                Panel.MEMBERS -> MembersSheet(state) { panel = null }
                Panel.SETTINGS -> state.session?.let { session -> TalkieSheet("设置", onDismiss = { panel = null }) {
                    UiBlock { UiLine("账号", session.displayName); HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant); UiLine("服务器", session.server) }
                    UiBlock { UiLine("桌面悬浮按钮", if (state.overlay.enabled) "开" else "关", onClick = { open(Panel.OVERLAY) }, tag = "overlay_settings") }
                    OutlinedButton(onClick = { runtime.release("LOGOUT_DIALOG"); logout = true }, colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("logout_button")) { Text("退出账号") }
                } }
                Panel.OVERLAY -> if (state.session != null) OverlaySettingsDialog(state.overlay, overlayPermission, runtime::updateOverlayOptions, runtime::resetOverlayPosition,
                    onDismiss = { panel = null }, onBack = { panel = Panel.SETTINGS })
                null -> Unit
            }
            if (logout && state.session != null) AlertDialog(onDismissRequest = { logout = false }, title = { Text("退出当前账号？") },
                confirmButton = { TextButton(onClick = { logout = false; panel = null; runtime.logout() }, modifier = Modifier.testTag("confirm_logout")) { Text("退出账号", color = MaterialTheme.colorScheme.error) } },
                dismissButton = { TextButton(onClick = { logout = false }) { Text("取消") } })
            if (blockedMicrophone && state.session != null) AlertDialog(onDismissRequest = { blockedMicrophone = false }, title = { Text("麦克风权限已关闭") }, text = { Text("可在系统设置中开启麦克风。仍可收听家人。") },
                confirmButton = { TextButton(onClick = {
                    blockedMicrophone = false
                    runCatching { appSettings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }
                        .onFailure { runtime.notice("无法打开系统设置，请在应用权限中开启麦克风") }
                }, modifier = Modifier.testTag("microphone_system_settings")) { Text("去设置") } },
                dismissButton = { TextButton(onClick = { blockedMicrophone = false }) { Text("取消") } })
        }
    }
}

@Composable
private fun LoginForm(state: TalkieState, runtime: TalkieRuntime, server: String, layout: TalkieLayout, onAdvanced: () -> Unit) {
    var username by rememberSaveable { mutableStateOf("") }
    // Passwords deliberately never enter saved-instance state.
    var password by remember { mutableStateOf("") }
    var reveal by remember { mutableStateOf(false) }
    val passwordFocus = remember { FocusRequester() }
    val login: () -> Unit = {
        if (!state.loggingIn && state.retryAfterSeconds == 0 && username.isNotBlank() && password.isNotEmpty()) {
            runtime.login(server, username.trim(), password); password = ""; reveal = false
        }
    }
    Box(Modifier.fillMaxSize().imePadding()) {
        IconButton(onClick = onAdvanced, modifier = Modifier.align(Alignment.TopEnd).padding(end = layout.padding.dp, top = 4.dp).testTag("advanced_settings")) { TalkieIcon("gear", description = "高级设置") }
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = layout.padding.dp)
            .padding(top = if (layout.wide) 8.dp else 56.dp, end = if (layout.wide && layout.compact) 44.dp else 0.dp)) {
            val brand: @Composable () -> Unit = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(if (layout.compact) 76.dp else 90.dp).clip(RoundedCornerShape(28.dp))
                        .background(Brush.linearGradient(listOf(Color(0xFF2AB980), Color(0xFF07835A)))), contentAlignment = Alignment.Center) { TalkieIcon("wave", Modifier.size(56.dp), Color.White) }
                    Text("家庭对讲机", Modifier.padding(top = if (layout.wide && layout.compact) 16.dp else 22.dp), fontSize = if (layout.tablet) 30.sp else if (layout.wide && layout.compact) 22.sp else 25.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            val fields: @Composable () -> Unit = {
                Column(Modifier.widthIn(max = 380.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (layout.wide && layout.compact) 10.dp else 14.dp)) {
                    OutlinedTextField(username, { username = it }, placeholder = { Text("账号") }, singleLine = true,
                        leadingIcon = { TalkieIcon("user", color = MaterialTheme.colorScheme.onSurfaceVariant) }, shape = RoundedCornerShape(17.dp), colors = loginFieldColors(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), keyboardActions = KeyboardActions(onNext = { passwordFocus.requestFocus() }),
                        modifier = Modifier.fillMaxWidth().testTag("username").semantics { contentDescription = "账号" })
                    OutlinedTextField(password, { password = it }, placeholder = { Text("密码") }, singleLine = true,
                        leadingIcon = { TalkieIcon("lock", color = MaterialTheme.colorScheme.onSurfaceVariant) },
                        trailingIcon = { IconButton(onClick = { reveal = !reveal }) { TalkieIcon(if (reveal) "eyeOff" else "eye", description = if (reveal) "隐藏密码" else "显示密码") } },
                        visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { login() }), shape = RoundedCornerShape(17.dp), colors = loginFieldColors(),
                        modifier = Modifier.fillMaxWidth().focusRequester(passwordFocus).testTag("password").semantics { contentDescription = "密码" })
                    Button(onClick = login, enabled = !state.loggingIn && state.retryAfterSeconds == 0 && username.isNotBlank() && password.isNotEmpty(), shape = RoundedCornerShape(17.dp),
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp).heightIn(min = 56.dp).testTag("login_button")) {
                        Text(if (state.loggingIn) "正在登录…" else if (state.retryAfterSeconds > 0) "请等待 ${state.retryAfterSeconds} 秒" else "登录", fontSize = 17.sp)
                    }
                    conciseNotice(state.notice)?.let { Text(it, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error, fontSize = 14.sp, textAlign = TextAlign.Center) }
                }
            }
            // Keep the focus and key-input chain intact during IME animations. A
            // viewport-sized column only scrolls when the fields no longer fit.
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight).padding(bottom = if (layout.wide) 8.dp else 24.dp),
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                if (layout.wide) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                    Box(Modifier.weight(.85f), contentAlignment = Alignment.Center) { brand() }
                    Box(Modifier.weight(1.15f), contentAlignment = Alignment.Center) { fields() }
                } else Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (layout.compact) 24.dp else 40.dp)) { brand(); fields() }
            }
        }
    }
}

@Composable
private fun loginFieldColors() = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = MaterialTheme.colorScheme.surface,
    focusedContainerColor = MaterialTheme.colorScheme.surface, unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant, focusedBorderColor = MaterialTheme.colorScheme.primary)

@Composable
private fun AdvancedServer(initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var server by remember { mutableStateOf(initial) }
    var error by remember { mutableStateOf<String?>(null) }
    TalkieSheet("高级设置", onDismiss) {
        Text("服务器地址", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(server, { server = it; error = null }, singleLine = true, isError = error != null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().testTag("server_url").semantics { contentDescription = "服务器地址" })
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 14.sp) }
        Button(onClick = { runCatching { ServerAddress(server, BuildConfig.DEBUG).base }.onSuccess(onSave).onFailure { error = "请输入有效的完整服务器地址" } },
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = RoundedCornerShape(16.dp)) { Text("保存") }
    }
}

@Composable
private fun Home(state: TalkieState, runtime: TalkieRuntime, layout: TalkieLayout, listen: () -> Unit, microphone: () -> Unit,
    overlay: OverlaySettingsPermissions, onSettings: () -> Unit, onMembers: () -> Unit, modal: Boolean) {
    val header: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().heightIn(min = if (layout.compact) 48.dp else 64.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("家庭频道", fontSize = if (layout.tablet) 32.sp else if (layout.compact) 23.sp else 26.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                val connection = connectionLabel(state.listening, state.connected, state.mediaReady, state.reconnecting)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val tone = if (connection == "已连接") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    Box(Modifier.size(7.dp).background(tone, CircleShape)); Text(connection, color = tone, fontSize = 13.sp)
                }
            }
            IconButton(onClick = onSettings, modifier = Modifier.testTag("settings_button")) { TalkieIcon("gear", description = "设置") }
        }
    }
    val dock: @Composable () -> Unit = {
        Column {
            Surface(shape = RoundedCornerShape(22.dp), border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), color = MaterialTheme.colorScheme.surface) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    DockToggle("收听", "headphones", state.listening, true, "listen_switch", Modifier.weight(1f), layout.compact && layout.wide, listen)
                    Box(Modifier.width(1.dp).height(28.dp).background(MaterialTheme.colorScheme.outlineVariant))
                    DockToggle("悬浮", "float", state.overlay.enabled, !overlay.pending, "overlay_switch", Modifier.weight(1f), layout.compact && layout.wide) {
                        runtime.release("OVERLAY_SWITCH"); if (state.overlay.enabled) overlay.disable() else overlay.enable()
                    }
                }
            }
            if (overlay.pending) TextButton(onClick = overlay::cancel, modifier = Modifier.align(Alignment.CenterHorizontally).testTag("overlay_cancel_enable")) { Text("取消本次开启") }
            Row(Modifier.fillMaxWidth().heightIn(min = if (layout.compact || layout.wide) 40.dp else 56.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                TalkieIcon(if (state.route.contains("耳机") || state.route.contains("蓝牙")) "headphones" else "speaker", Modifier.size(18.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                Text(state.route, Modifier.padding(start = 7.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
            }
        }
    }
    val outer = Modifier.fillMaxSize().padding(horizontal = layout.padding.dp).then(if (layout.scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
    if (layout.wide) Row(outer.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(.46f).then(if (layout.scroll) Modifier.heightIn(min = 260.dp) else Modifier.fillMaxHeight())) {
            header(); Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { Members(state, layout, onMembers) }; dock()
        }
        Box(Modifier.weight(.54f).then(if (layout.scroll) Modifier.heightIn(min = 260.dp) else Modifier.fillMaxHeight()), contentAlignment = Alignment.Center) { PttChannel(state, runtime, layout, microphone, listen, modal) }
    } else Column(outer, horizontalAlignment = Alignment.CenterHorizontally) {
        header(); Members(state, layout, onMembers)
        Box(Modifier.fillMaxWidth().then(if (layout.scroll) Modifier.heightIn(min = 280.dp) else Modifier.weight(1f)), contentAlignment = Alignment.Center) { PttChannel(state, runtime, layout, microphone, listen, modal) }
        dock()
    }
}

@Composable
private fun DockToggle(label: String, icon: String, checked: Boolean, enabled: Boolean, tag: String, modifier: Modifier, compact: Boolean, action: () -> Unit) {
    Row(modifier.heightIn(min = if (compact) 56.dp else 64.dp).clip(RoundedCornerShape(22.dp)).clickable(enabled = enabled, role = Role.Switch, onClick = action).testTag(tag)
        .semantics(mergeDescendants = true) { contentDescription = label; toggleableState = if (checked) androidx.compose.ui.state.ToggleableState.On else androidx.compose.ui.state.ToggleableState.Off },
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        TalkieIcon(icon, Modifier.size(if (compact) 18.dp else 21.dp), if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        Text(label, Modifier.padding(horizontal = if (compact) 4.dp else 6.dp), fontSize = if (compact) 14.sp else 16.sp, fontWeight = FontWeight.Medium)
        Box(Modifier.size(34.dp, 21.dp).clip(CircleShape).background(if (checked) Color(0xFF13A46F) else MaterialTheme.colorScheme.outlineVariant).padding(3.dp), contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart) {
            Box(Modifier.size(15.dp).background(Color.White, CircleShape))
        }
    }
}

private fun displayedMembers(state: TalkieState): List<Member> {
    val session = state.session ?: return emptyList()
    val self = state.members.find { it.id == session.userId } ?: Member(session.userId, session.displayName, state.listening, state.mediaReady)
    return listOf(self) + if (state.connected) state.members.filter { it.id != session.userId } else emptyList()
}

@Composable
private fun Members(state: TalkieState, layout: TalkieLayout, onMembers: () -> Unit) {
    val people = displayedMembers(state)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    val cell = maxWidth / people.size.coerceIn(4,5)
    Row(Modifier.fillMaxWidth().padding(top = if (layout.compact && layout.wide) 4.dp else if (layout.compact || layout.wide) 8.dp else 20.dp, bottom = if (layout.compact && layout.wide) 4.dp else 8.dp)) {
        people.take(if (people.size > 5) 4 else 5).forEachIndexed { index, member ->
            Column(Modifier.width(cell).clip(RoundedCornerShape(15.dp)).clickable(onClick = onMembers).padding(vertical = 4.dp)
                .semantics(mergeDescendants = true) { contentDescription = "${if (member.id == state.session?.userId) "我" else member.name}，${memberStatus(state, member)}" }, horizontalAlignment = Alignment.CenterHorizontally) {
                Avatar(member, state, layout.avatar.dp, index)
                Text(if (member.id == state.session?.userId) "我" else member.name, Modifier.padding(top = if (layout.compact && layout.wide) 6.dp else 8.dp), fontSize = if (layout.tablet) 17.sp else 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (people.size > 5) Column(Modifier.width(cell).clip(RoundedCornerShape(15.dp)).clickable(onClick = onMembers).padding(vertical = 4.dp)
            .semantics(mergeDescendants = true) { contentDescription = "查看全部 ${people.size} 人" }, horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(layout.avatar.dp).background(MaterialTheme.colorScheme.surfaceVariant, CircleShape), contentAlignment = Alignment.Center) { Text("+${people.size - 4}", fontSize = 20.sp) }
            Text("全部", Modifier.padding(top = 8.dp), fontSize = 14.sp)
        }
    }
    }
}

@Composable
private fun Avatar(member: Member, state: TalkieState, side: Dp, index: Int) {
    val active = state.holderId == member.id && (state.transmitting || state.receiving)
    val tone = if (member.id == state.session?.userId) MaterialTheme.colorScheme.error else Color(0xFF368AE5)
    val swatches = listOf(Color(0xFFCDEEE0) to Color(0xFF106749), Color(0xFFFFDFD1) to Color(0xFFA64A32), Color(0xFFDBEAFF) to Color(0xFF265A96), Color(0xFFEDE4FF) to Color(0xFF6A4A99))
    val (lightBg, lightFg) = swatches[index % swatches.size]
    val dark = isSystemInDarkTheme()
    val bg = if (dark) androidx.compose.ui.graphics.lerp(Color(0xFF14231F), lightFg, .34f) else lightBg
    val fg = if (dark) lightBg else lightFg
    Box(Modifier.size(side).then(if (active) Modifier.border(2.dp, tone, CircleShape).padding(4.dp) else Modifier), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().background(bg, CircleShape), contentAlignment = Alignment.Center) { Text(if (member.id == state.session?.userId) "我" else member.name.take(1), fontSize = (side.value * .39f).sp, color = fg, fontWeight = FontWeight.SemiBold) }
        if (state.connected) Box(Modifier.size(12.dp).align(Alignment.BottomEnd).border(2.dp, MaterialTheme.colorScheme.background, CircleShape).background(Color(0xFF24BB80), CircleShape))
    }
}

private fun memberStatus(state: TalkieState, member: Member): String = when {
    state.holderId == member.id && (state.transmitting || state.receiving) -> "正在讲话"
    !state.connected -> connectionLabel(state.listening, state.connected, state.mediaReady, state.reconnecting)
    member.listening && member.ready -> "收听中"
    else -> "在线"
}

@Composable
private fun MembersSheet(state: TalkieState, onDismiss: () -> Unit) {
    val people = displayedMembers(state)
    TalkieSheet(if (state.connected) "在线成员 · ${people.size}" else "成员", onDismiss) {
        UiBlock { people.forEachIndexed { index, member ->
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(member, state, 40.dp, index)
                Text(if (member.id == state.session?.userId) "${member.name} · 我" else member.name, Modifier.weight(1f).padding(horizontal = 12.dp), fontSize = 16.sp)
                Text(memberStatus(state, member), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            }
        } }
    }
}

@Composable
private fun PttChannel(state: TalkieState, runtime: TalkieRuntime, layout: TalkieLayout, microphone: () -> Unit, listen: () -> Unit, modal: Boolean) {
    val mode = talkieMode(TalkieUiInput(state.listening, state.connected, state.mediaReady, state.reconnecting, state.permission, state.micUnavailable,
        state.focus, state.requesting, state.transmitting, state.receiving, state.holderId != null, state.members.count { it.id != state.session?.userId && it.listening && it.ready }))
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val diameter = min(layout.pttLimit.toFloat(), min(maxWidth.value * .74f, maxHeight.value * .74f)).coerceAtLeast(80f).dp
        val tones = when (mode) {
            TalkieMode.TRANSMITTING -> listOf(Color(0xFFFF7865), Color(0xFFE94249), Color(0xFFD9313E))
            TalkieMode.RECEIVING -> listOf(Color(0xFF5AACFF), Color(0xFF247FE5), Color(0xFF1961BB))
            TalkieMode.REQUESTING -> listOf(Color(0xFFFFBD50), Color(0xFFD47B05))
            TalkieMode.READY -> listOf(Color(0xFF29BD88), Color(0xFF109B6B), Color(0xFF087B56))
            TalkieMode.MICROPHONE, TalkieMode.MIC_UNAVAILABLE, TalkieMode.OFF -> listOf(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.secondaryContainer)
            else -> listOf(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.surfaceVariant)
        }
        val fg = when(mode) {
            TalkieMode.READY, TalkieMode.TRANSMITTING, TalkieMode.RECEIVING -> Color.White
            TalkieMode.REQUESTING -> Color(0xFF382402)
            TalkieMode.MICROPHONE, TalkieMode.MIC_UNAVAILABLE, TalkieMode.OFF -> MaterialTheme.colorScheme.onSecondaryContainer
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        val action: (() -> Unit)? = when (mainButtonAction(mode)) {
            MainButtonAction.MICROPHONE, MainButtonAction.RETRY -> microphone
            MainButtonAction.LISTEN -> listen
            else -> null
        }
        var held by remember { mutableStateOf(false) }
        val pressedScale by animateFloatAsState(if (held || state.transmitting || state.requesting) .966f else 1f, tween(130), label = "ptt press")
        // Read animation state only in the drawing layer. Avoid recomposing the
        // whole PTT and its input handlers every frame while processing audio.
        val phase = if (mode == TalkieMode.REQUESTING || mode == TalkieMode.TRANSMITTING || mode == TalkieMode.RECEIVING) {
            // Cap redraws for the decorative pulse and waveform, including on
            // high-refresh displays. The indicator never drives recording.
            produceState(0f, mode) {
                val period = if (mode == TalkieMode.REQUESTING) 1000f else 1250f
                var previous = withFrameMillis { it }
                while (true) {
                    delay(50)
                    val frame = withFrameMillis { it }
                    val scale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
                    if (scale > 0) value = (value + (frame - previous) / (period * scale)) % 1f
                    previous = frame
                }
            }
        } else null
        Box(Modifier.size(diameter * 1.36f).graphicsLayer { scaleX = pressedScale; scaleY = pressedScale }, contentAlignment = Alignment.Center) {
            Box(Modifier.matchParentSize().graphicsLayer {
                val halo = if (mode == TalkieMode.TRANSMITTING) 1f + .035f * kotlin.math.sin(checkNotNull(phase).value * Math.PI * 2).toFloat() else 1f
                scaleX = halo; scaleY = halo
            }
                .background(tones[0].copy(alpha = .035f), CircleShape).border(1.dp, tones[0].copy(alpha = .12f), CircleShape)
                .padding(diameter * .09f).background(tones[0].copy(alpha = .05f), CircleShape).border(1.dp, tones[0].copy(alpha = .17f), CircleShape))
            if (mode == TalkieMode.REQUESTING) Canvas(Modifier.size(diameter * 1.16f)) {
                drawArc(Color(0xFFF5AA29), checkNotNull(phase).value * 360f, 100f, false, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
            }
            PttButton(state, runtime, mode, diameter, Brush.linearGradient(tones), fg, action, modal, phase) { held = it }
        }
        if (state.requesting) TextButton(onClick = { runtime.release("CANCEL_BUTTON") }, modifier = Modifier.align(Alignment.BottomCenter).testTag("cancel_request")) { Text("取消本次申请") }
    }
}

@Composable
private fun PttButton(state: TalkieState, runtime: TalkieRuntime, mode: TalkieMode, diameter: Dp, brush: Brush,
    foreground: Color, clickAction: (() -> Unit)?, modal: Boolean, phase: State<Float>?, onHeld: (Boolean) -> Unit) {
    val latestMode by rememberUpdatedState(mode)
    val clickIdentity = remember(mode, modal, state.session) { Any() }
    val latestIdentity by rememberUpdatedState(clickIdentity)
    val latestCanPress by rememberUpdatedState(mode == TalkieMode.READY && state.canPress && !modal)
    val latestClick by rememberUpdatedState(if (modal) null else clickAction)
    val latestHeld by rememberUpdatedState(onHeld)
    val focus = remember(runtime) { FocusTransitions { runtime.release("KEYBOARD_FOCUS_LOST") } }
    var keyboardRequest by remember { mutableStateOf<String?>(null) }
    var actionKeyHeld by remember { mutableStateOf(false) }
    var actionKeyMode by remember { mutableStateOf<TalkieMode?>(null) }
    var actionKeyIdentity by remember { mutableStateOf<Any?>(null) }
    val enabled = !modal && ((mode == TalkieMode.READY && state.canPress) || state.requesting || state.transmitting || clickAction != null)
    DisposableEffect(runtime) { onDispose { runtime.release("PTT_DISPOSED") } }
    val speaker = state.members.find { it.id == state.holderId }?.name ?: "家人"
    val label = if (mode == TalkieMode.RECEIVING) "$speaker 正在讲话" else mode.label
    Column(Modifier.size(diameter).clip(CircleShape).background(brush).testTag("ptt_button")
        .semantics {
            role = Role.Button
            contentDescription = if (clickAction != null) label else "按住说话，获准并振动后开麦，松手结束"
            stateDescription = when(mode) { TalkieMode.TRANSMITTING -> "正在发言"; TalkieMode.REQUESTING -> "等待授权，未开麦"; else -> label }
            if (!state.transmitting) liveRegion = LiveRegionMode.Polite
            if (!enabled) disabled()
            // Never convert an accessibility click into a latched microphone hold.
            if (enabled && clickAction != null) onClick(label = label) { clickAction(); true }
        }
        .onFocusChanged { focus.update(it.isFocused); if (!it.isFocused) { keyboardRequest = null; actionKeyHeld = false; actionKeyMode = null; latestHeld(false) } }
        .onKeyEvent { event ->
            if (event.key == Key.Escape) { runtime.release("ESCAPE"); keyboardRequest = null; actionKeyHeld = false; actionKeyMode = null; latestHeld(false); true }
            else if (event.key == Key.Spacebar || event.key == Key.Enter || event.key == Key.DirectionCenter) {
                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                    if (latestClick != null) { actionKeyHeld = true; actionKeyMode = latestMode; actionKeyIdentity = latestIdentity }
                    else if (latestCanPress) { keyboardRequest = runtime.press(); latestHeld(true) }
                }
                if (event.type == KeyEventType.KeyUp) {
                    keyboardRequest?.let { runtime.release("KEY_UP", it) }; keyboardRequest = null
                    latestHeld(false)
                    if (actionKeyHeld) {
                        actionKeyHeld = false
                        if (actionKeyMode?.let { completeMainClick(it, latestMode, true, actionKeyIdentity === latestIdentity) }?.let { it != MainButtonAction.NONE } == true) latestClick?.invoke()
                        actionKeyMode = null; actionKeyIdentity = null
                    }
                }
                true
            } else false
        }.focusable(enabled)
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false); down.consume()
                if (!insidePtt(down.position.x, down.position.y, size.width, size.height)) return@awaitEachGesture
                val click = latestClick
                val startMode = latestMode
                val identity = latestIdentity
                val request = if (click == null && latestCanPress) runtime.press() else null
                if (click != null || request != null) latestHeld(true)
                var reason = "POINTER_DISPOSED"
                var completed = false
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val pointer = event.changes.find { it.id == down.id }
                        if (pointer == null) { reason = "POINTER_CANCEL"; break }
                        val p = pointer.position
                        if (pointer.isConsumed || !insidePtt(p.x,p.y,size.width,size.height)) { reason = "POINTER_CANCEL"; break }
                        if (!pointer.pressed) { reason = "POINTER_UP"; completed = true; pointer.consume(); break }
                        pointer.consume()
                    }
                } finally { latestHeld(false); if (request != null) runtime.release(reason, request) }
                if (click != null && completeMainClick(startMode, latestMode, completed, identity === latestIdentity) != MainButtonAction.NONE) latestClick?.invoke()
            }
        }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        if (mode == TalkieMode.RECEIVING) Canvas(Modifier.size(diameter * .46f, diameter * .26f).graphicsLayer {}) {
            val angle = checkNotNull(phase).value * 2 * Math.PI
            waveHeights.forEachIndexed { i, height ->
                val h = size.height * height * (.67f + .33f * kotlin.math.sin(angle + i * .9f).toFloat())
                val x = size.width * (i + .5f) / waveHeights.size
                drawLine(foreground, androidx.compose.ui.geometry.Offset(x,(size.height-h)/2), androidx.compose.ui.geometry.Offset(x,(size.height+h)/2), size.width/38f, StrokeCap.Round)
            }
        } else TalkieIcon(when(mode) { TalkieMode.MICROPHONE, TalkieMode.MIC_UNAVAILABLE, TalkieMode.INTERRUPTED -> "micOff"; TalkieMode.OFF -> "headphones"; TalkieMode.RECONNECTING -> "offline"; TalkieMode.CONNECTING -> "reset"; TalkieMode.ALONE -> "user"; else -> "micSolid" },
            Modifier.size(diameter * if (state.transmitting) .23f else .29f), foreground)
        Text(label, Modifier.padding(horizontal = 14.dp, vertical = 8.dp).then(if (mode == TalkieMode.MICROPHONE) Modifier.testTag("microphone_permission") else Modifier), color = foreground, fontSize = if (diameter < 190.dp) 17.sp else if (diameter > 280.dp) 28.sp else 23.sp,
            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (state.transmitting) Text("${state.secondsLeft} 秒", color = if (state.secondsLeft <= 5) Color(0xFFBB2430) else foreground, fontSize = 18.sp,
            fontWeight = if (state.secondsLeft <= 5) FontWeight.Bold else FontWeight.Medium,
            modifier = if (state.secondsLeft <= 5) Modifier.background(Color.White, CircleShape).padding(horizontal = 12.dp, vertical = 2.dp) else Modifier)
        if (mode == TalkieMode.MIC_UNAVAILABLE) Text("点击重试", color = foreground, fontSize = 13.sp)
    }
}

private val waveHeights = floatArrayOf(.14f,.27f,.45f,.26f,.67f,.92f,.57f,.38f,.76f,1f,.71f,.34f,.54f,.32f,.18f)
