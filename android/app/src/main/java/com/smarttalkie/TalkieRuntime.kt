package com.smarttalkie

import android.Manifest
import android.app.Application
import android.app.AppOpsManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.media.AudioManager
import android.media.ToneGenerator
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.webrtc.IceCandidate
import org.webrtc.PeerConnectionFactory
import org.webrtc.Logging
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.random.Random

data class Member(val id: String, val name: String, val listening: Boolean, val ready: Boolean)
data class TalkieState(
    val session: Session? = null, val loggingIn: Boolean = false,
    val overlay: OverlayOptions = OverlayOptions(),
    val retryAfterSeconds: Int = 0,
    val listening: Boolean = false, val foreground: Boolean = false,
    val connected: Boolean = false, val mediaReady: Boolean = false,
    val focus: Boolean = false, val permission: Boolean = false,
    val micUnavailable: Boolean = false, val reconnecting: Boolean = false,
    val members: List<Member> = emptyList(), val holderId: String? = null,
    val requesting: Boolean = false, val transmitting: Boolean = false,
    val canPress: Boolean = false, val secondsLeft: Int = 60,
    val receiving: Boolean = false,
    val route: String = "扬声器", val notice: String = "",
    val serverInput: String = BuildConfig.DEFAULT_SERVER,
)

class TalkieApp : Application() {
    lateinit var runtime: TalkieRuntime; private set
    override fun onCreate() {
        super.onCreate()
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(this).createInitializationOptions())
        Logging.enableLogToDebugOutput(Logging.Severity.LS_NONE)
        runtime = TalkieRuntime(this)
    }
}

/** Application scope, owned by the user-started foreground service while listening.
 * Only the Main dispatcher changes connection, floor or native microphone state.
 */
class TalkieRuntime(private val app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store = SessionStore(app)
    private val preferences = app.getSharedPreferences("installation", 0)
    private val deviceId = preferences.getString("device_id", null) ?: UUID.randomUUID().toString().also {
        preferences.edit().putString("device_id", it).apply()
    }
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
    private val overlayPrefs = OverlayPreferences(app)
    private val mutable = MutableStateFlow(TalkieState(session = store.load(), overlay = overlayPrefs.read()))
    val state = mutable.asStateFlow()
    private var socket: WebSocket? = null
    private var rtc: RtcAudio? = null
    private var generation = 0
    private var connectionId = "none"
    private val versions = StateVersions()
    private var connectingAt = 0L
    private var lastPongAt = 0L
    private var lastPingAt = 0L
    private var lastStatsAt = 0L
    private var seq = 0L
    private var acceptedPong = 0L
    private val clock = LeaseClock()
    private var requestAt = 0L
    private var loginRetryUntil = 0L
    private var receivedPackets = 0L
    private var receivingUntil = 0L
    private var attempts = 0
    private var reconnect: Job? = null
    private var connectJob: Job? = null
    private data class Ping(val at: Long, val request: String?, val lease: String?)
    private val pings = linkedMapOf<Long, Ping>()
    var service: ListeningService? = null
    private val floor = FloorMachine(::effect, ::diagnostic)
    private val mic = MicrophonePolicy()
    private val appOps = app.getSystemService(AppOpsManager::class.java)
    private var playoutTailUntil = 0L
    private val interaction = PttInteraction(floor, ::clientState)
    private var activityStarted = false
    private var focusedWindow = false
    private var unlocked = false
    private var pendingEnable = false
    private var lastEnvironmentCheck = 0L
    private val surface = lazy {
        OverlayWindow(app, object : OverlayActions {
            override fun press(): String? = overlayPress()
            override fun release(requestId: String, reason: String) {
                interaction.release(requestId, reason, overlay = true)
                publish()
            }
            override fun close() = setOverlayEnabled(false)
            override fun unavailable() = overlayUnavailable()
        })
    }
    private var rendered: Pair<OverlayOptions, OverlayFrame>? = null
    private val audio = AudioRoute(app, { focused ->
        floor.environment(audioFocus = focused)
        rtc?.setPlayout(focused)
        mutable.update { it.copy(focus = focused, notice = if (focused || !it.listening) "" else "系统音频中断") }
        clientState(); publish()
    }, { route -> mutable.update { it.copy(route = route) } })

    init {
        mutable.value.session?.let { s ->
            if (runCatching { ServerAddress(s.server, BuildConfig.DEBUG) }.isFailure) {
                store.clear(); mutable.update { it.copy(session = null) }
            } else mutable.update { it.copy(serverInput = s.server) }
        }
        scope.launch {
            while (isActive) {
                delay(if (state.value.listening) 100 else 1000)
                val now = SystemClock.elapsedRealtime()
                mutable.update { it.copy(retryAfterSeconds = ((loginRetryUntil - now + 999) / 1000).toInt().coerceAtLeast(0)) }
                if (state.value.listening && (floor.requestId != null || now - lastEnvironmentCheck >= 1000)) {
                    lastEnvironmentCheck = now
                    checkEnvironment()
                }
                val wasTalking = floor.transmitting
                floor.tick(now)
                if (wasTalking && !floor.transmitting) mutable.update { it.copy(notice = "本次发言已结束，请松手后重试") }
                if (floor.requestId != null && !floor.transmitting && now - requestAt > 3000) {
                    floor.end("REQUEST_TIMEOUT"); mutable.update { it.copy(notice = "申请超时，请松手重试") }
                }
                if (mutable.value.listening) {
                    reconcileDirection()
                    if (socket != null && !floor.connected && now - connectingAt > 8000) lost("连接超时，正在重连")
                    if (floor.connected && now - lastPongAt > Protocol.LEASE_MS) lost("心跳超时，正在重连")
                    if (floor.connected && now - lastPingAt >= Protocol.HEARTBEAT_MS) heartbeat(now)
                    if (now - lastStatsAt >= 1000) { lastStatsAt = now; rtc?.stats(connectionId) }
                }
                publish()
            }
        }
    }

    fun setServerInput(value: String) { if (BuildConfig.DEBUG && state.value.session == null) mutable.update { it.copy(serverInput = value) } }
    private fun canRecord() =
        ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    // Read the configured policy, without starting an op. Evaluating a
    // foreground-only permission while the screen is off yields IGNORED,
    // which is temporary and must not tear down a working receiver.
    private fun recordingBlocked(): Boolean {
        val mode = try {
            appOps.unsafeCheckOpRawNoThrow(AppOpsManager.OPSTR_RECORD_AUDIO, app.applicationInfo.uid, app.packageName)
        } catch (_: SecurityException) {
            return false // OEM restriction on checking our own op. Rely on AudioRecord callbacks.
        }
        return mode == AppOpsManager.MODE_IGNORED || mode == AppOpsManager.MODE_ERRORED
    }

    private fun checkEnvironment() {
        unlocked = InteractionMonitor.unlocked(app)
        val granted = canRecord()
        mic.permission(granted)
        if (mic.wantsSender && recordingBlocked()) mic.failed()
        syncMicrophone()
        if (state.value.overlay.enabled && (!granted || !InteractionMonitor.overlayAllowed(app))) {
            setOverlayEnabled(false)
            notice("悬浮按钮权限已失效，请在应用内重新开启")
        }
    }

    private fun syncMicrophone() {
        val canSend = mic.canRequest(rtc?.hasSender == true)
        if (floor.permission != canSend) floor.environment(permission = canSend)
        mutable.update { it.copy(permission = mic.granted, micUnavailable = mic.unavailable) }
    }

    private fun microphoneFailed() {
        mic.permission(canRecord())
        mic.failed()
        syncMicrophone() // End any pending request or active lease before changing the transport.
        publish()
    }

    fun retryMicrophone() {
        checkEnvironment()
        if (!state.value.foreground || !mic.granted || !mic.unavailable) return
        if (recordingBlocked()) {
            notice("麦克风受限，请检查系统设置")
            return
        }
        mic.retry()
        syncMicrophone()
        publish()
    }

    private fun reconcileDirection() {
        val active = rtc ?: return
        val playing = floor.mediaReady && (floor.busy || SystemClock.elapsedRealtime() < playoutTailUntil)
        if (!mic.needsNewConnection(active.hasSender, playing)) return
        diagnostic("media_switch sender=${mic.wantsSender}")
        disconnect()
        connect()
    }

    fun permissionChanged() = interactionChanged(false)
    fun interactionChanged(screenOff: Boolean) {
        if (screenOff) {
            unlocked = false
            floor.end("SCREEN_OFF")
        } else checkEnvironment()
        publish()
    }
    fun activityVisible(visible: Boolean) {
        activityStarted = visible
        if (!visible) focusedWindow = false
        interactionChanged(false)
    }
    fun windowFocus(hasFocus: Boolean) {
        focusedWindow = hasFocus
        if (!hasFocus && !interaction.overlayActive) floor.end("WINDOW_FOCUS_LOST")
        interactionChanged(false)
    }
    fun foreground(visible: Boolean) {
        diagnostic("lifecycle foreground=$visible")
        mutable.update { it.copy(foreground = visible) }
        checkEnvironment()
        if (visible && pendingEnable) setOverlayEnabled(true)
        if (visible && state.value.listening && state.value.overlay.enabled) armOverlay()
        publish()
    }
    private val activityReady get() = activityStarted && state.value.foreground && focusedWindow && unlocked
    private val overlayVisible get() = state.value.run {
        !activityStarted && !foreground && unlocked && listening && session != null && overlay.enabled &&
            permission && service?.overlayArmed == true
    }
    private fun heldOverlay() = overlayVisible && surface.isInitialized() && surface.value.isHeldAndVisible()
    private fun syncInteraction() = interaction.sync(activityReady, interaction.overlayActive && heldOverlay())

    private fun saveOverlay(options: OverlayOptions) {
        overlayPrefs.save(options)
        mutable.update { it.copy(overlay = options) }
    }
    fun updateOverlayOptions(options: OverlayOptions) {
        saveOverlay(options.copy(enabled = state.value.overlay.enabled, idleOpacity = options.idleOpacity.coerceIn(.1f, 1f)))
        publish()
    }
    fun resetOverlayPosition() {
        try { surface.value.resetPosition() } catch (_: RuntimeException) { overlayUnavailable() }
    }
    fun setOverlayEnabled(enabled: Boolean) {
        pendingEnable = false
        if (enabled) {
            if (state.value.session == null || !canRecord() || !InteractionMonitor.overlayAllowed(app)) {
                notice("请先允许麦克风和悬浮窗权限")
                return
            }
            // ActivityResult can arrive before onResume. Never launch a service from the settings screen.
            if (!state.value.foreground) { pendingEnable = true; return }
            checkEnvironment()
            saveOverlay(state.value.overlay.copy(enabled = true))
            if (state.value.listening) armOverlay() else startListening()
        } else {
            if (interaction.overlayActive) interaction.release(null, "OVERLAY_DISABLED", overlay = true)
            saveOverlay(state.value.overlay.copy(enabled = false))
            service?.armOverlay(false)
        }
        publish()
    }
    private fun armOverlay() {
        if (!state.value.overlay.enabled || !state.value.foreground) return
        if (service?.armOverlay(true) != true) {
            setOverlayEnabled(false)
            overlayHint("系统限制了悬浮发言，请回到应用按住说话")
        }
    }
    private fun overlayHint(message: String) {
        notice(message)
        Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
    }
    private fun overlayUnavailable() {
        setOverlayEnabled(false)
        overlayHint("系统无法显示悬浮按钮，请回到应用检查权限")
    }
    private fun renderOverlay() {
        if (!overlayVisible) {
            if (rendered != null) {
                rendered = null
                if (surface.isInitialized()) surface.value.hide()
            }
            return
        }
        val mode = when {
            !floor.connected || !floor.mediaReady || !floor.audioFocus -> OverlayMode.OFFLINE
            floor.transmitting -> OverlayMode.TALKING
            floor.requestId != null -> OverlayMode.REQUESTING
            floor.busy -> OverlayMode.RECEIVING
            !floor.permission -> OverlayMode.OFFLINE
            floor.listeners == 0 -> OverlayMode.NO_LISTENERS
            else -> OverlayMode.READY
        }
        val options = state.value.overlay
        val frame = OverlayFrame(mode, state.value.secondsLeft)
        if (rendered?.first == options && rendered?.second == frame) return
        rendered = options to frame
        // A vendor may reject window-context creation before the surface can signal unavailable().
        try { surface.value.show(options, frame) } catch (_: RuntimeException) { overlayUnavailable() }
    }

    private fun overlayPress(): String? {
        checkEnvironment()
        if (!heldOverlay()) return null
        if (floor.busy) { busyTone(); return null }
        val id = UUID.randomUUID().toString()
        requestAt = SystemClock.elapsedRealtime()
        if (!interaction.pressOverlay(id, heldOverlay())) {
            syncInteraction()
            return null
        }
        diagnostic("overlay_request request_id=$id")
        publish()
        return id
    }
    fun notice(message: String) { mutable.update { it.copy(notice = message) } }
    fun refreshAudioRoute() { audio.refresh() }

    fun login(server: String, username: String, password: String) {
        if (state.value.loggingIn || state.value.retryAfterSeconds > 0) return
        val address = runCatching { ServerAddress(server, BuildConfig.DEBUG) }.getOrElse {
            notice(it.message ?: "服务器地址无效"); return
        }
        if (!Regex("[A-Za-z0-9_-]{3,32}").matches(username)) {
            notice("账号限 3–32 位字母、数字、下划线或短横线"); return
        }
        if (password.toByteArray().size !in 12..128) {
            notice("密码长度须为 12–128 字节"); return
        }
        mutable.update { it.copy(loggingIn = true, notice = "") }
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val body = Protocol.login(username, password, deviceId)
                    val request = Request.Builder().url(address.http("api/login"))
                        .post(body.toString().toRequestBody(JSON)).build()
                    http.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) throw LoginFailure(response.code, response.header("Retry-After")?.toIntOrNull()?.coerceIn(1, 3600) ?: 60)
                        val o = JSONObject(response.body?.string() ?: error("empty"))
                        val user = o.getJSONObject("user")
                        Session(address.base, o.getString("token"), user.getString("id"), user.getString("display_name"))
                    }
                }
            }
            result.onSuccess { session ->
                runCatching { store.save(session) }.onSuccess {
                    mutable.update { it.copy(session = session, serverInput = address.base, notice = "") }
                }.onFailure { notice("无法安全保存会话，请重试") }
            }.onFailure {
                if ((it as? LoginFailure)?.code == 429) loginRetryUntil = SystemClock.elapsedRealtime() + it.retryAfter * 1000L
                notice(when ((it as? LoginFailure)?.code) {
                    401, 403 -> "用户名或密码错误，或账号已停用"
                    429 -> "登录过于频繁，请稍后再试"
                    else -> "登录失败，请检查服务器地址与网络"
                })
            }
            mutable.update { it.copy(loggingIn = false) }
        }
    }

    fun logout() {
        val session = state.value.session
        stopListening()
        store.clear(); mutable.update { TalkieState(serverInput = it.serverInput, foreground = it.foreground,
            overlay = it.overlay, permission = it.permission) }
        if (session != null) scope.launch(Dispatchers.IO) {
            runCatching {
                http.newCall(Request.Builder().url(ServerAddress(session.server, BuildConfig.DEBUG).http("api/logout"))
                    .header("Authorization", "Bearer ${session.token}").post(ByteArray(0).toRequestBody(null)).build())
                    .execute().close()
            }
        }
    }
    fun startListening() {
        if (state.value.session == null || !state.value.foreground || state.value.listening) return
        runCatching { ContextCompat.startForegroundService(app, Intent(app, ListeningService::class.java)) }
            .onFailure {
                if (state.value.overlay.enabled) setOverlayEnabled(false)
                notice("无法开启收听，请回到应用前台重试")
            }
    }
    fun serviceStarted() {
        if (state.value.listening) return
        if (state.value.session == null) { service?.stopSelf(); return }
        mutable.update { it.copy(listening = true, notice = "") }
        floor.environment(listening = true)
        attempts = 0
        mic.retry()
        checkEnvironment()
        armOverlay()
        audio.start(); connect()
    }
    fun stopListening() {
        shutdownListening()
        app.stopService(Intent(app, ListeningService::class.java))
    }
    fun shutdownListening() {
        pendingEnable = false
        floor.environment(listening = false)
        syncInteraction()
        clientState()
        mutable.update { it.copy(listening = false, connected = false, mediaReady = false,
            members = emptyList(), holderId = null, notice = "") }
        reconnect?.cancel(); reconnect = null; connectJob?.cancel(); connectJob = null
        disconnect()
        audio.stop(); publish()
    }
    fun press(): String? {
        permissionChanged()
        if (!activityReady || !floor.canRequest) { diagnostic("press_ignored"); return null }
        requestAt = SystemClock.elapsedRealtime()
        val id = UUID.randomUUID().toString()
        floor.press(id); publish()
        return id
    }
    fun release(reason: String = "USER_RELEASE", request: String? = null) {
        if (request != null && request != floor.requestId) { diagnostic("gesture_release_ignored request_id=$request"); return }
        interaction.release(request, reason, overlay = false); publish()
    }

    private fun busyTone() {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 35)
            tone.startTone(ToneGenerator.TONE_PROP_NACK, 90)
            scope.launch { delay(150); tone.release() }
        }
    }
    private fun effect(effect: FloorMachine.Effect) {
        when (effect) {
            is FloorMachine.Effect.StopCapture -> { rtc?.setCapture(false); service?.microphone(false) }
            is FloorMachine.Effect.StartCapture -> {
                val overlay = interaction.overlayActive
                val visible = if (overlay) heldOverlay() && InteractionMonitor.overlayAllowed(app) else activityReady
                if (!visible || !InteractionMonitor.unlocked(app) || !canRecord() || rtc == null || !serviceMicrophone()) {
                    floor.end("CAPTURE_START_FAILED")
                    if (overlay) overlayHint("无法启动麦克风，请回到应用按住说话")
                    else notice("麦克风无法启动，请检查权限并重试")
                } else rtc?.setCapture(true)
            }
            is FloorMachine.Effect.Confirm -> {
                val vibrate = !interaction.overlayActive || state.value.overlay.vibrate
                if (vibrate) runCatching {
                    app.getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createOneShot(35, VibrationEffect.DEFAULT_AMPLITUDE))
                }
                val current = generation
                scope.launch {
                    if (vibrate) delay(40)
                    if (current == generation && floor.floorId == effect.floorId) {
                        checkEnvironment()
                        syncInteraction()
                        floor.confirmed(effect.floorId, SystemClock.elapsedRealtime())
                        publish()
                    }
                }
            }
            is FloorMachine.Effect.Request -> send("floor_request") { put("request_id", effect.requestId) }
            is FloorMachine.Effect.Cancel -> send("floor_cancel") { put("request_id", effect.requestId) }
            is FloorMachine.Effect.Release -> send("floor_release") { put("request_id", effect.requestId); put("lease_id", effect.floorId) }
        }
    }
    private fun serviceMicrophone() = runCatching { service?.microphone(true) == true }.getOrDefault(false)
    private fun publish() {
        syncInteraction()
        val remaining = if (floor.transmitting) ((floor.talkUntil - SystemClock.elapsedRealtime() + 999) / 1000).toInt().coerceAtLeast(0) else 60
        mutable.update { it.copy(connected = floor.connected, mediaReady = floor.mediaReady,
            reconnecting = it.listening && attempts > 0,
            requesting = floor.requestId != null && !floor.transmitting, transmitting = floor.transmitting,
            canPress = activityReady && floor.canRequest, secondsLeft = remaining,
            receiving = it.holderId != null && it.holderId != it.session?.userId && SystemClock.elapsedRealtime() < receivingUntil) }
        renderOverlay()
    }
    private fun send(type: String, body: JSONObject.() -> Unit = {}) {
        socket?.send(Protocol.frame(type, body).toString())
    }
    private fun clientState() {
        if (floor.connected) send("client_state") {
            put("listening", floor.listening); put("foreground", floor.foreground)
            put("audio_ready", floor.mediaReady && floor.audioFocus)
        }
    }
    private fun heartbeat(now: Long) {
        lastPingAt = now; seq++
        pings[seq] = Ping(now, floor.requestId, floor.floorId)
        while (pings.size > 8) pings.remove(pings.keys.first())
        send("ping") {
            put("seq", seq)
            floor.floorId?.let { put("lease_id", it); put("request_id", floor.requestId) }
        }
    }
    private fun connect() {
        val session = state.value.session ?: return
        if (!state.value.listening) return
        val current = ++generation
        val address = ServerAddress(session.server, BuildConfig.DEBUG)
        connectJob = scope.launch {
            val auth = withContext(Dispatchers.IO) {
                runCatching { http.newCall(Request.Builder().url(address.http("api/me"))
                    .header("Authorization", "Bearer ${session.token}").build()).execute().use { it.code } }.getOrDefault(0)
            }
            if (current != generation || !state.value.listening) return@launch
            if (AuthPolicy.revokedHttp(auth)) { revoked("EXPIRED"); return@launch }
            if (auth != 200) { lost("连接失败，正在重连"); return@launch }
            connectingAt = SystemClock.elapsedRealtime()
            socket = http.newWebSocket(Request.Builder().url(address.webSocket())
                .header("Authorization", "Bearer ${session.token}").header("Sec-WebSocket-Protocol", "talkie.v1").build(),
                object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) { scope.launch {
                        if (current != generation) return@launch
                        if (text.toByteArray().size > 128 * 1024) { lost("信令过大，连接已重建"); return@launch }
                        runCatching { message(Protocol.parse(text), current) }.onFailure { lost("信令格式异常，正在重连") }
                    } }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { scope.launch {
                        if (current != generation) return@launch
                        if (AuthPolicy.revokedSocket(code)) revoked("EXPIRED")
                        else if (code == 4002) incompatible() else lost("连接已断开，正在重连")
                    } }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { scope.launch {
                        if (current == generation) { if (AuthPolicy.revokedSocket(code)) revoked("EXPIRED") else lost("连接已断开，正在重连") }
                    } }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { scope.launch {
                        if (current != generation) return@launch
                        if (AuthPolicy.revokedHttp(response?.code ?: 0)) revoked("EXPIRED") else lost("网络异常，正在重连")
                    } }
                })
        }
    }
    private fun disconnect() {
        floor.environment(connected = false, mediaReady = false, permission = false, busy = false, listeners = 0)
        generation++
        socket?.cancel(); socket = null
        rtc?.close(); rtc = null
        connectionId = "none"; versions.reset(); pings.clear(); acceptedPong = 0
        receivedPackets = 0; receivingUntil = 0; playoutTailUntil = 0
        mutable.update { it.copy(members = emptyList(), holderId = null) }
    }
    private fun lost(reason: String) {
        diagnostic("connection_lost")
        disconnect(); notice(reason); publish()
        if (!state.value.listening || state.value.session == null || reconnect?.isActive == true) return
        val backoff = minOf(8000L, 500L shl attempts.coerceAtMost(4))
        attempts++
        reconnect = scope.launch {
            delay((backoff * Random.nextDouble(0.8, 1.2)).toLong().coerceAtMost(8000))
            reconnect = null; connect()
        }
    }
    private fun incompatible() { stopListening(); notice("协议版本不兼容，请更新客户端后重试") }
    private fun revoked(reason: String) {
        stopListening(); store.clear()
        mutable.update { it.copy(session = null, notice = when (reason) {
            "REPLACED" -> "账号已在另一台设备登录，请重新登录"
            "DISABLED" -> "账号已停用，请联系管理员"
            "PASSWORD_RESET" -> "密码已重置，请重新登录"
            "KICKED" -> "管理员已将此设备下线"
            else -> "会话已结束，请重新登录"
        }) }
    }
    private fun localDeadline(epoch: Long, now: Long, max: Long) =
        clock.deadline(epoch, now, max)

    private fun message(o: JSONObject, current: Int) {
        if (o.getInt("v") != 1) { incompatible(); return }
        val type = o.getString("type")
        if (!floor.connected && type != "welcome" && type != "session_revoked") { lost("服务握手异常"); return }
        val now = SystemClock.elapsedRealtime()
        when (type) {
            "welcome" -> {
                if (floor.connected || o.getString("self_id") != state.value.session?.userId) { lost("服务握手异常"); return }
                connectionId = o.getString("connection_id"); versions.reset()
                clock.reset(o.getLong("server_time_ms"), now)
                lastPongAt = now; lastPingAt = 0
                floor.environment(connected = true)
                snapshot(o)
                clientState()
                checkEnvironment()
                diagnostic("media_start sender=${mic.wantsSender}")
                rtc = RtcAudio(app, hasSender = mic.wantsSender,
                    microphoneFailed = { if (current == generation) microphoneFailed() },
                    offer = { sdp -> if (current == generation) send("rtc_offer") { put("sdp", sdp) } },
                    candidate = { c -> if (current == generation) send("rtc_ice") {
                        put("candidate", c?.sdp ?: JSONObject.NULL); put("sdp_mid", c?.sdpMid ?: JSONObject.NULL)
                        put("sdp_mline_index", c?.sdpMLineIndex ?: JSONObject.NULL)
                    } }, ready = { ready -> if (current == generation) {
                        floor.environment(mediaReady = ready)
                        if (ready) { attempts = 0; notice("") }
                        clientState(); publish()
                    } }, failed = { if (current == generation) lost("语音通道中断，正在重连") },
                    reported = { _, received -> if (current == generation) {
                        if (received > receivedPackets) receivingUntil = SystemClock.elapsedRealtime() + 1500
                        receivedPackets = received; publish()
                    } })
                syncMicrophone()
                rtc?.setPlayout(floor.audioFocus)
                rtc?.negotiate()
            }
            "state" -> snapshot(o)
            "pong" -> {
                val number = o.getLong("seq")
                val ping = pings.remove(number)
                if (number > acceptedPong && ping != null) {
                    acceptedPong = number; lastPongAt = now
                    // Account for the full RTT to avoid granting extra life to a delayed pong.
                    clock.observe(o.getLong("server_time_ms"), now, now - ping.at)
                    if (ping.lease != null && ping.lease == floor.floorId && ping.request == floor.requestId &&
                        o.optString("lease_id") == floor.floorId && o.has("lease_expires_at_ms")) {
                        floor.renew(ping.lease, now, localDeadline(o.getLong("lease_expires_at_ms"), now, 2500))
                    }
                }
            }
            "floor_granted" -> {
                checkEnvironment()
                syncInteraction()
                floor.grant(o.getString("request_id"), o.getString("lease_id"), now,
                    localDeadline(o.getLong("lease_expires_at_ms"), now, 2500),
                    localDeadline(o.getLong("talk_deadline_ms"), now, 60_000))
                if (floor.floorId == o.getString("lease_id")) versions.granted(o.getLong("state_version"))
            }
            "floor_denied" -> {
                val matched = o.getString("request_id") == floor.requestId
                floor.denied(o.getString("request_id"))
                if (matched && o.getString("code") == "BUSY") busyTone()
                if (matched) notice(when (o.getString("code")) {
                    "BUSY" -> "家人正在讲话，请松手后再试"
                    "NO_LISTENERS" -> "暂无其他家人收听"
                    else -> "暂时无法发言，请松手后重试"
                })
            }
            "floor_cancelled" -> floor.denied(o.getString("request_id"))
            "floor_revoked" -> {
                floor.revoked(o.getString("lease_id"), "SERVER_${safeCode(o.optString("reason"))}")
                if (o.optString("reason") == "NO_LISTENERS") notice("其他家人已停止收听，发言已结束")
            }
            "rtc_answer" -> { val sdp = o.getString("sdp"); require(sdp.toByteArray().size <= 65536); rtc?.answer(sdp) }
            "rtc_ice" -> rtc?.remoteCandidate(if (o.isNull("candidate")) null else IceCandidate(
                o.getString("sdp_mid"), o.getInt("sdp_mline_index"), o.getString("candidate")))
            "session_revoked" -> revoked(o.getString("reason"))
            "error" -> {
                val request = o.optString("request_id").takeIf { it.isNotEmpty() }
                val matched = request == null || request == floor.requestId
                floor.error(request, safeCode(o.optString("code")))
                if (matched) notice("服务器暂时无法处理请求，请松手重试")
                if (o.optString("code") == "RTC_NEGOTIATION_FAILED") lost("语音协商失败，正在重连")
            }
            else -> { /* Future optional server event; it cannot grant microphone access. */ }
        }
        publish()
    }
    private fun snapshot(o: JSONObject) {
        val version = o.getLong("state_version")
        if (!versions.accept(version)) { diagnostic("snapshot_ignored state_version=$version"); return }
        val array = o.getJSONArray("members")
        val members = (0 until array.length()).map { index -> array.getJSONObject(index).let {
            Member(it.getString("id"), it.getString("display_name"), it.getBoolean("listening"), it.getBoolean("rtc_ready"))
        } }
        val holder = o.optJSONObject("floor")?.getString("holder_id")
        val ownId = state.value.session?.userId
        if (floor.floorId != null && (holder != ownId || o.optJSONObject("floor")?.optString("lease_id") != floor.floorId)) {
            diagnostic("snapshot_floor_changed state_version=$version")
            floor.end("SNAPSHOT_FLOOR_CHANGED")
        }
        val remoteSpeaking = holder != null && holder != ownId
        // Signaling can beat the last buffered audio frames to the listener.
        if (floor.busy && !remoteSpeaking) playoutTailUntil = SystemClock.elapsedRealtime() + 350
        floor.environment(listeners = members.count { it.id != ownId && it.listening && it.ready }, busy = remoteSpeaking)
        mutable.update { it.copy(members = members, holderId = holder) }
        // Snapshots only describe state. They are never a grant and cannot open the microphone.
    }
    private class LoginFailure(val code: Int, val retryAfter: Int) : Exception()
    private fun diagnostic(event: String) {
        if (BuildConfig.DEBUG) Log.i(RtcAudio.TAG, "connection=${connectionId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80)} t=${SystemClock.elapsedRealtime()} ${event.replace(Regex("[^A-Za-z0-9_ =:.-]"), "_").take(500)}")
    }
    private fun safeCode(code: String) = code.takeIf { Regex("[A-Z_]{1,40}").matches(it) } ?: "UNKNOWN"
    companion object { private val JSON = "application/json; charset=utf-8".toMediaType() }
}
