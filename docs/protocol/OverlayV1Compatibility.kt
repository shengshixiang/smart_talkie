package com.smarttalkie

/** Exercises real pure product components, with Android visibility and wire I/O stubbed.
 * This is still NOT execution of OverlayWindow or TalkieRuntime.
 */
private class ProductHarness(private val afterState: ((FloorMachine) -> Unit)? = null) {
    val events = mutableListOf<String>()
    var attachedVisibleUnlocked = true
    var activityReady = false
    var callbackHeld = false
    private var serial = 0
    val floor = FloorMachine({ effect ->
        events += when (effect) {
            FloorMachine.Effect.StopCapture -> "stop"
            is FloorMachine.Effect.Request -> "request:${effect.requestId}"
            is FloorMachine.Effect.Cancel -> "cancel:${effect.requestId}"
            is FloorMachine.Effect.Release -> "release:${effect.requestId}:${effect.floorId}"
            is FloorMachine.Effect.Confirm -> "confirm"
            is FloorMachine.Effect.StartCapture -> "capture"
        }
    })
    val interaction = PttInteraction(floor) {
        events += "state:${floor.foreground}"
        if (floor.foreground) afterState?.invoke(floor)
    }
    val gesture: OverlayGesture = OverlayGesture(8f, ::press,
        { id, reason -> interaction.release(id, reason, overlay = true); sync() },
        { _, _ -> events += "drag" })
    init {
        floor.environment(listening = true, connected = true, mediaReady = true,
            audioFocus = true, permission = true, listeners = 1)
        events.clear()
    }
    private fun heldVisible(): Boolean = gesture.held && attachedVisibleUnlocked
    private fun press(): String? {
        callbackHeld = heldVisible()
        if (!callbackHeld) return null
        val id = "00000000-0000-4000-8000-${(++serial).toString().padStart(12, '0')}"
        return if (interaction.pressOverlay(id, heldVisible())) id else null
    }
    fun sync() = interaction.sync(activityReady, heldVisible())
    fun hold(): String {
        gesture.down(0, 0f, 0f); gesture.tick(150)
        return checkNotNull(floor.requestId)
    }
    fun talk(): String {
        val id = hold(); floor.grant(id, "lease", 0); floor.confirmed("lease", 40)
        check(floor.transmitting); return id
    }
}

private var checks = 0
private val failures = mutableListOf<String>()
private fun verify(name: String, run: () -> Unit) {
    try {
        run(); checks++; println("PASS product components: $name")
    } catch (error: IllegalStateException) {
        failures += "$name: ${error.message}"
        println("FAIL product components: ${failures.last()}")
    }
}
private fun List<String>.ordered(vararg expected: String) {
    var after = -1
    for (event in expected) {
        val next = indices.firstOrNull { it > after && this[it] == event }
        check(next != null) { "Expected ${expected.toList()} in $this" }; after = next
    }
}

fun main() {
    verify("held is true inside press; true precedes request; stop/release precede false") {
        val h = ProductHarness(); val id = h.talk(); check(h.callbackHeld)
        h.events.ordered("state:true", "request:$id", "confirm", "capture")
        println("TRACE valid hold: ${h.events}")
        h.events.clear(); h.gesture.up()
        h.events.ordered("stop", "release:$id:lease", "state:false")
        println("TRACE normal overlay release: ${h.events}")
        check(!h.gesture.held && !h.floor.transmitting && !h.floor.foreground)
    }
    verify("ordinary background and idle overlay cannot request") {
        val h = ProductHarness(); h.sync(); h.floor.press("background")
        check(h.events.none { it.startsWith("request:") || it == "capture" })
        check(!h.floor.foreground && h.floor.listening && h.floor.mediaReady)
    }
    verify("tap, drag and repeat ticks do not produce requests") {
        repeat(20) {
            val h = ProductHarness(); h.gesture.down(0, 0f, 0f); h.gesture.tick(149); h.gesture.up(); h.gesture.tick(1000)
            check(h.floor.requestId == null && !h.floor.transmitting)
            h.gesture.down(0, 0f, 0f); h.gesture.move(20f, 0f, true); h.gesture.tick(150); h.gesture.up()
            check(h.floor.requestId == null && !h.floor.transmitting)
        }
    }
    verify("hidden hold never invokes a successful request") {
        val h = ProductHarness(); h.attachedVisibleUnlocked = false
        h.gesture.down(0, 0f, 0f); h.gesture.tick(150)
        check(!h.callbackHeld && !h.floor.foreground && h.floor.requestId == null)
    }
    verify("cancel before grant, then stale grant and confirm, never capture") {
        val h = ProductHarness(); val id = h.hold(); h.events.clear(); h.gesture.cancel("CANCEL")
        h.events.ordered("stop", "cancel:$id", "state:false")
        h.floor.grant(id, "late", 0); h.floor.confirmed("late", 40)
        check("release:$id:late" in h.events && "capture" !in h.events)
    }
    verify("release during vibration never captures") {
        val h = ProductHarness(); val id = h.hold(); h.floor.grant(id, "lease", 0)
        h.gesture.up(); h.floor.confirmed("lease", 40)
        check("capture" !in h.events && !h.floor.transmitting)
    }
    for (reason in listOf("LOCK", "SCREEN_OFF", "DETACHED", "HIDDEN", "OBSCURED")) {
        verify("$reason stops; visibility restoration cannot reuse the held gesture") {
            val h = ProductHarness(); val id = h.talk(); h.events.clear()
            h.attachedVisibleUnlocked = false; h.sync()
            h.events.ordered("stop", "release:$id:lease", "state:false")
            h.attachedVisibleUnlocked = true; h.sync(); h.gesture.tick(1000)
            check(h.floor.requestId == null && !h.floor.transmitting && !h.floor.foreground)
        }
    }
    for (reason in listOf("PERMISSION", "AUDIO_FOCUS", "LISTENERS", "CONNECTION", "MEDIA")) {
        verify("$reason loss stops; recovery cannot automatically request") {
            val h = ProductHarness(); val id = h.talk(); h.events.clear()
            when (reason) {
                "PERMISSION" -> h.floor.environment(permission = false)
                "AUDIO_FOCUS" -> h.floor.environment(audioFocus = false)
                "LISTENERS" -> h.floor.environment(listeners = 0)
                "CONNECTION" -> h.floor.environment(connected = false)
                "MEDIA" -> h.floor.environment(mediaReady = false)
            }
            h.sync(); h.events.ordered("stop", "release:$id:lease", "state:false")
            h.floor.environment(permission = true, audioFocus = true, listeners = 1, connected = true, mediaReady = true)
            h.sync(); h.gesture.tick(1000)
            check(h.floor.requestId == null && !h.floor.foreground && !h.floor.transmitting)
        }
    }
    verify("null request consumes actual gesture, including later channel recovery") {
        val h = ProductHarness(); h.floor.environment(busy = true)
        h.gesture.down(0, 0f, 0f); h.gesture.tick(150)
        h.floor.environment(busy = false); h.gesture.tick(1000)
        check(h.floor.requestId == null && !h.floor.foreground)
        h.gesture.up(); h.hold(); check(h.floor.requestId != null)
    }
    verify("null press after synchronous permission invalidation restores foreground without release") {
        val h = ProductHarness { floor -> floor.environment(permission = false) }
        h.gesture.down(0, 0f, 0f); h.gesture.tick(150)
        check(h.floor.requestId == null && !h.interaction.overlayActive)
        check(!h.floor.foreground) { "press returned null without release but foreground remained true: ${h.events}" }
        check(h.events.none { it.startsWith("request:") || it.startsWith("release:") })
        h.events.ordered("state:true", "state:false")
        println("TRACE failed press, no release: ${h.events}")
    }
    verify("failed overlay press cannot lower existing real foreground") {
        val h = ProductHarness(); h.activityReady = true; h.sync(); h.events.clear()
        check(!h.interaction.pressOverlay("invalid-overlay", false))
        check(h.floor.foreground && !h.interaction.overlayActive && h.floor.requestId == null)
        check(!h.interaction.pressOverlay("visible-overlay", true))
        check(h.floor.foreground && h.events.none { it == "state:false" || it.startsWith("request:") })
        h.floor.environment(permission = false)
        check(!h.interaction.pressOverlay("permission-failed", true))
        check(h.floor.foreground && h.events.none { it == "state:false" })
        println("TRACE failed overlay press from real foreground: foreground=${h.floor.foreground}, events=${h.events}")
    }
    verify("server denial and lease expiry withdraw temporary qualification") {
        for (denial in listOf(true, false)) {
            val h = ProductHarness(); val id = if (denial) h.hold() else h.talk()
            if (denial) h.floor.denied(id) else h.floor.tick(2500)
            h.sync(); h.gesture.tick(3000)
            check(!h.floor.foreground && h.floor.requestId == null && !h.floor.transmitting)
        }
    }
    verify("moving out then back does not request again") {
        val h = ProductHarness(); h.talk(); h.gesture.move(20f, 0f, false); h.gesture.move(0f, 0f, true)
        h.gesture.tick(1000)
        check(!h.floor.foreground && !h.floor.transmitting && h.floor.requestId == null)
        check(h.events.count { it.startsWith("request:") } == 1)
    }
    verify("new interactive Activity cancels overlay and retains real foreground") {
        val h = ProductHarness(); val id = h.talk(); h.events.clear()
        h.activityReady = true; h.sync()
        h.events.ordered("stop", "release:$id:lease")
        check(h.floor.foreground && !h.floor.transmitting && !h.interaction.overlayActive)
    }
    verify("Activity release retains true; unrelated surface releases are ignored") {
        val h = ProductHarness(); h.activityReady = true; h.sync(); h.floor.press("activity")
        h.interaction.release("activity", "STALE_OVERLAY", overlay = true)
        check(h.floor.requestId == "activity")
        h.events.clear(); h.interaction.release("activity", "UP", overlay = false); h.sync()
        h.events.ordered("stop", "cancel:activity")
        check(h.floor.foreground && h.floor.requestId == null)
        println("TRACE Activity release: foreground=${h.floor.foreground}, events=${h.events}")
    }
    verify("real Activity focus loss cancels; focus restoration does not restart capture") {
        val h = ProductHarness(); h.activityReady = true; h.sync(); h.floor.press("activity")
        h.floor.grant("activity", "lease", 0); h.floor.confirmed("lease", 40)
        check(h.floor.transmitting); h.events.clear(); h.activityReady = false; h.sync()
        h.events.ordered("stop", "release:activity:lease", "state:false")
        h.activityReady = true; h.sync(); h.floor.confirmed("lease", 50)
        check(h.floor.foreground && !h.floor.transmitting && h.floor.requestId == null)
    }
    verify("max duration cannot extend and expired renewal cannot resume capture") {
        val h = ProductHarness(); val id = h.hold()
        h.floor.grant(id, "lease", 0, 100000, 60000); h.floor.confirmed("lease", 40)
        check(h.floor.transmitting); h.floor.tick(60000); h.sync()
        check(!h.floor.transmitting && !h.floor.foreground)
        h.floor.renew("lease", 60001, 100000); h.floor.confirmed("lease", 60002)
        check(!h.floor.transmitting && h.floor.requestId == null)
    }
    verify("synchronous invalidation during press releases returned id once") {
        var released = 0
        lateinit var gesture: OverlayGesture
        gesture = OverlayGesture(8f, { gesture.cancel("HIDE_IN_PRESS"); "request" },
            { id, _ -> check(id == "request"); released++ }, { _, _ -> })
        gesture.down(0, 0f, 0f); gesture.tick(150); gesture.up()
        check(released == 1 && !gesture.held)
    }
    println("RESULT $checks passed, ${failures.size} failed; executing real PttInteraction, OverlayGesture and FloorMachine")
    println("STUBBED Android attachment/screen/permissions and WS I/O; no OverlayWindow/TalkieRuntime execution")
    check(failures.isEmpty()) { failures.joinToString("; ") }
}
