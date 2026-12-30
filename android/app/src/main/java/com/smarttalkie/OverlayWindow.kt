package com.smarttalkie

import android.app.KeyguardManager
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.roundToInt

/** Main-thread WindowManager surface; the runtime owns all microphone and foreground effects. */
class OverlayWindow(context: Context, private val actions: OverlayActions) : OverlaySurface {
    private val app = context.applicationContext
    private val configuredContext = runCatching {
        val display = app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            ?: error("Default display unavailable")
        val displayContext = app.createDisplayContext(display)
        if (Build.VERSION.SDK_INT >= 30)
            displayContext.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        else displayContext
    }
    private val windowContext = configuredContext.getOrDefault(app)
    private val manager = windowContext.getSystemService(WindowManager::class.java)
    private val power = app.getSystemService(PowerManager::class.java)
    private val keyguard = app.getSystemService(KeyguardManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val positions = OverlayPositionStore(app)
    private var options = OverlayOptions()
    private var frame = OverlayFrame(OverlayMode.READY)
    private var shown = false
    private var listeningForConfiguration = false
    private var failing = false
    private var landscape = false
    private var bounds = OverlayBounds(0, 0, 1, 1)
    private var bubbleSize = 1
    private var point = OverlayPoint(0, 0)
    private var dragStart = point
    private var downRawX = 0f
    private var downRawY = 0f
    private val idle = OverlayIdle()
    private var pointerId = -1
    private var closeAttached = false
    private val closeHeight get() = dp(80)
    private val gesture = OverlayGesture(ViewConfiguration.get(windowContext).scaledTouchSlop.toFloat(),
        press = {
            if (isHeldAndVisible()) actions.press()
            else { cancelGesture("OVERLAY_NOT_VISIBLE"); null }
        }, release = actions::release, drag = ::moveBubble)
    private val bubble = OverlayBubbleView(windowContext, ::touch, ::cancelGesture, ::configurationChanged)
    private val closeView = OverlayCloseView(windowContext)
    private val params = layout(1, 1)
    private val closeParams = layout(1, 1, touchable = false)
    private val hold = Runnable {
        if (actuallyVisible()) gesture.tick(SystemClock.uptimeMillis())
        else cancelGesture("OVERLAY_NOT_VISIBLE")
        updateOpacity()
    }
    private val fade = Runnable { updateOpacity() }
    private val reconfigure = Runnable { reflow() }
    private val configuration = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) = configurationChanged()
        override fun onLowMemory() = Unit
    }

    override fun show(options: OverlayOptions, frame: OverlayFrame) {
        if (!options.enabled) { hide(); return }
        if (configuredContext.isFailure || !Settings.canDrawOverlays(app)) { fail(); return }
        val resize = this.options.size != options.size
        this.options = options
        this.frame = frame
        bubble.frame = frame
        if (gesture.interacting && (frame.mode == OverlayMode.OFFLINE || frame.mode == OverlayMode.NO_LISTENERS || frame.mode == OverlayMode.RECEIVING))
            cancelGesture("OVERLAY_STATE_INVALID")
        if (shown) {
            if (resize) { cancelGesture("OVERLAY_SIZE_CHANGED"); reflow() }
            updateOpacity()
            return
        }
        if (!readGeometry()) return
        point = bounds.restore(positions.load(landscape), bubbleSize)
        applyPoint()
        idle.interact(SystemClock.uptimeMillis())
        shown = true
        try {
            manager.addView(bubble, params)
            app.registerComponentCallbacks(configuration)
            listeningForConfiguration = true
            bubble.setOnApplyWindowInsetsListener { _, insets -> configurationChanged(); insets }
            bubble.requestApplyInsets()
            updateOpacity()
        } catch (_: RuntimeException) { fail() }
    }

    override fun hide() {
        shown = false
        cancelGesture("OVERLAY_HIDDEN")
        handler.removeCallbacksAndMessages(null)
        bubble.setOnApplyWindowInsetsListener(null)
        if (listeningForConfiguration) {
            app.unregisterComponentCallbacks(configuration)
            listeningForConfiguration = false
        }
        if (bubble.isAttachedToWindow || bubble.parent != null) {
            try { manager.removeViewImmediate(bubble) } catch (_: RuntimeException) { /* Already removed by the system. */ }
        }
    }

    override fun resetPosition() {
        positions.clear()
        if (!shown) return
        cancelGesture("OVERLAY_POSITION_RESET")
        if (!readGeometry()) return
        point = bounds.restore(null, bubbleSize); applyPoint(); updateWindow()
    }

    override fun isHeldAndVisible(): Boolean = gesture.held && actuallyVisible()

    private fun actuallyVisible(): Boolean = runCatching {
        shown && bubble.isAttachedToWindow && bubble.isShown &&
            bubble.windowVisibility == View.VISIBLE && bubble.alpha > 0f &&
            power.isInteractive && !keyguard.isKeyguardLocked && Settings.canDrawOverlays(app) &&
            bubble.getGlobalVisibleRect(Rect())
    }.getOrDefault(false)

    private fun touch(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && BuildConfig.DEBUG)
            Log.i("SmartTalkieRTC", "t=${SystemClock.elapsedRealtime()} overlay_down")
        if (event.flags and (MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED) != 0) {
            cancelGesture("OVERLAY_OBSCURED"); return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!actuallyVisible() || !inside(event.x, event.y)) return false
                pointerId = event.getPointerId(0)
                dragStart = point
                downRawX = event.rawX; downRawY = event.rawY
                idle.interact(SystemClock.uptimeMillis())
                gesture.down(event.eventTime, event.rawX, event.rawY)
                handler.removeCallbacks(hold)
                handler.postAtTime(hold, event.eventTime + OverlayGesture.HOLD_MS)
                updateOpacity()
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(pointerId)
                if (index < 0 || event.pointerCount != 1) cancelGesture("OVERLAY_POINTER_LOST")
                else gesture.move(event.rawX, event.rawY, inside(event.x, event.y))
                if (gesture.dragging) handler.removeCallbacks(hold)
            }
            MotionEvent.ACTION_UP -> {
                // Process final displacement even when Android coalesced the last MOVE.
                gesture.move(event.rawX, event.rawY, inside(event.x, event.y))
                val wasDragging = gesture.dragging
                val close = wasDragging && bounds.inCloseZone(event.rawX, event.rawY, closeHeight)
                gesture.up()
                finishTouch()
                if (close) { hide(); actions.close() }
                else if (wasDragging) {
                    point = if (options.snap) bounds.snap(point, bubbleSize) else bounds.clamp(point, bubbleSize)
                    applyPoint()
                    if (updateWindow()) positions.save(landscape, bounds.save(point, bubbleSize))
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_OUTSIDE -> cancelGesture("OVERLAY_CANCEL")
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> cancelGesture("OVERLAY_MULTITOUCH")
        }
        return true
    }

    private fun inside(x: Float, y: Float): Boolean {
        val dx = x - bubbleSize / 2f; val dy = y - bubbleSize / 2f
        return dx * dx + dy * dy <= bubbleSize * bubbleSize / 4f
    }

    private fun moveBubble(dx: Float, dy: Float) {
        point = bounds.clamp(OverlayPoint(dragStart.x + dx.roundToInt(), dragStart.y + dy.roundToInt()), bubbleSize)
        applyPoint()
        if (!updateWindow()) return
        showCloseZone()
        closeView.targeted = bounds.inCloseZone(downRawX + dx, downRawY + dy, closeHeight)
    }

    private fun showCloseZone() {
        if (closeAttached || !shown) return
        closeParams.width = maxOf(1, bounds.right - bounds.left)
        closeParams.height = minOf(closeHeight, maxOf(1, bounds.bottom - bounds.top))
        closeParams.x = bounds.left; closeParams.y = bounds.bottom - closeParams.height
        try { manager.addView(closeView, closeParams); closeAttached = true }
        catch (_: RuntimeException) { fail() }
    }

    private fun removeCloseZone() {
        if (!closeAttached && closeView.parent == null) return
        closeAttached = false
        try { manager.removeViewImmediate(closeView) } catch (_: RuntimeException) { }
        closeView.targeted = false
    }

    private fun cancelGesture(reason: String) {
        gesture.cancel(reason)
        finishTouch()
    }

    private fun finishTouch() {
        handler.removeCallbacks(hold)
        pointerId = -1
        removeCloseZone()
        idle.interact(SystemClock.uptimeMillis())
        updateOpacity()
        scheduleFade()
    }

    private fun scheduleFade() {
        handler.removeCallbacks(fade)
        val deadline = idle.lastInteraction + OverlayIdle.DELAY_MS
        if (shown && !idle.active && deadline > SystemClock.uptimeMillis()) handler.postAtTime(fade, deadline)
    }

    private fun updateOpacity() {
        bubble.alpha = idle.opacity(SystemClock.uptimeMillis(),
            gesture.interacting || frame.mode == OverlayMode.TALKING || frame.mode == OverlayMode.REQUESTING ||
                frame.mode == OverlayMode.RECEIVING, options.idleOpacity)
        scheduleFade()
    }

    private fun configurationChanged() {
        if (!shown) return
        handler.removeCallbacks(reconfigure)
        handler.post(reconfigure)
    }

    private fun reflow() {
        if (!shown) return
        val oldBounds = bounds; val oldSize = bubbleSize; val oldLandscape = landscape
        if (!readGeometry()) return
        if (bounds == oldBounds && bubbleSize == oldSize && landscape == oldLandscape) return
        cancelGesture("OVERLAY_CONFIGURATION_CHANGED")
        positions.save(oldLandscape, oldBounds.save(point, oldSize))
        point = bounds.restore(positions.load(landscape), bubbleSize)
        applyPoint(); updateWindow()
    }

    private fun readGeometry(): Boolean = try {
        val config = windowContext.resources.configuration
        landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
        val medium = if (config.smallestScreenWidthDp >= 600) 64 else 56
        bubbleSize = dp(when (options.size) { OverlaySize.SMALL -> medium - 8; OverlaySize.MEDIUM -> medium; OverlaySize.LARGE -> medium + 12 })
        bounds = if (Build.VERSION.SDK_INT >= 30) {
            val metrics = manager.currentWindowMetrics
            val rect = metrics.bounds
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or
                WindowInsets.Type.displayCutout() or WindowInsets.Type.systemGestures())
            OverlayBounds(insets.left, insets.top, rect.width() - insets.right, rect.height() - insets.bottom)
        } else {
            @Suppress("DEPRECATION")
            val display = Point().also { manager.defaultDisplay.getRealSize(it) }
            val insets = bubble.rootWindowInsets
            val cutout = insets?.displayCutout
            @Suppress("DEPRECATION")
            OverlayBounds(maxOf(insets?.systemWindowInsetLeft ?: 0, insets?.systemGestureInsets?.left ?: 0, cutout?.safeInsetLeft ?: 0),
                maxOf(insets?.systemWindowInsetTop ?: systemDimension("status_bar_height"), cutout?.safeInsetTop ?: 0),
                display.x - maxOf(insets?.systemWindowInsetRight ?: 0, insets?.systemGestureInsets?.right ?: 0, cutout?.safeInsetRight ?: 0),
                display.y - maxOf(insets?.systemWindowInsetBottom ?: systemDimension("navigation_bar_height"),
                    insets?.systemGestureInsets?.bottom ?: 0, cutout?.safeInsetBottom ?: 0))
        }
        bubbleSize = minOf(bubbleSize, maxOf(1, minOf(bounds.right - bounds.left, bounds.bottom - bounds.top)))
        true
    } catch (_: RuntimeException) {
        fail()
        false
    }

    private fun systemDimension(name: String): Int {
        val id = app.resources.getIdentifier(name, "dimen", "android")
        return if (id != 0) app.resources.getDimensionPixelSize(id) else dp(24)
    }

    private fun applyPoint() {
        params.width = bubbleSize; params.height = bubbleSize; params.x = point.x; params.y = point.y
    }

    private fun updateWindow(): Boolean {
        if (!shown) return false
        return try { manager.updateViewLayout(bubble, params); true }
        catch (_: RuntimeException) { fail(); false }
    }

    private fun fail() {
        if (failing) return
        failing = true
        try { hide(); actions.unavailable() } finally { failing = false }
    }

    private fun layout(width: Int, height: Int, touchable: Boolean = true) = WindowManager.LayoutParams(
        width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            (if (!touchable) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0), PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        if (Build.VERSION.SDK_INT >= 30) setFitInsetsTypes(0)
        title = if (touchable) "Smart Talkie microphone" else "Smart Talkie close area"
    }

    private fun dp(value: Int) = (value * windowContext.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
}
