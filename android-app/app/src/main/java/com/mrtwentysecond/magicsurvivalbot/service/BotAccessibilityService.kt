package com.mrtwentysecond.magicsurvivalbot.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import com.mrtwentysecond.magicsurvivalbot.config.BotConfig
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

class BotAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    // Self-chaining 0ms-gap joystick state (all mutated on mainHandler!)
    private var activeStroke: GestureDescription.StrokeDescription? = null
    private var isJoystickActive = false
    private var isGestureInFlight = false
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var joystickHeldSinceMs = 0L
    private var lastDispatchMs = 0L
    private var microJitterSign = 1f

    // Latest desired steering command updated by BotForegroundService
    @Volatile
    private var desiredAngleRad = 0f
    @Volatile
    private var latestConfig = BotConfig()
    @Volatile
    private var latestScreenW = 1080
    @Volatile
    private var latestScreenH = 2400

    // Automatic HyperOS fallback if `willContinue` strokes get cancelled
    private var consecutiveContinueCancels = 0
    @Volatile
    var autoSwitchedToSwipe: Boolean = false
        private set

    // Live diagnostic telemetry shown on Floating Pill
    @Volatile
    var hasGestureCapability: Boolean = false
        private set
    @Volatile
    var gestureOkCount: Int = 0
        private set
    @Volatile
    var gestureFailCount: Int = 0
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        refreshCapabilityState()
    }

    fun refreshCapabilityState(): Boolean {
        val caps = serviceInfo?.capabilities ?: 0
        val ok = (caps and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES) != 0
        hasGestureCapability = ok
        return ok
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString().orEmpty()
            if (pkg.isBlank() || pkg == packageName || pkg in IGNORED_OVERLAY_PACKAGES) return
            currentForegroundPackage = pkg
            val target = targetGamePackage
            if (target.isNotBlank() && pkg != target) {
                releaseJoystick()
            }
        }
    }

    override fun onInterrupt() {
        releaseJoystick()
    }

    override fun onDestroy() {
        releaseJoystick()
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun resetTelemetry() {
        gestureOkCount = 0
        gestureFailCount = 0
        consecutiveContinueCancels = 0
        autoSwitchedToSwipe = false
        refreshCapabilityState()
    }

    fun gestureStatusTag(): String = when {
        !hasGestureCapability -> "G:NO_CAP!"
        gestureFailCount >= 2 && gestureOkCount == 0 -> "G:BLOKIR($gestureFailCount)"
        gestureOkCount == 0 -> "G:WAIT"
        autoSwitchedToSwipe -> "G:SWP($gestureOkCount)"
        else -> "G:OK($gestureOkCount)"
    }

    /**
     * Update the target steering angle and kick off the 0ms-gap self-chaining joystick loop.
     */
    fun steerJoystick(angleRad: Float, config: BotConfig, screenW: Int, screenH: Int) {
        if (screenW <= 0 || screenH <= 0) return
        desiredAngleRad = angleRad
        latestConfig = config
        latestScreenW = screenW
        latestScreenH = screenH

        mainHandler.post {
            if (!hasGestureCapability) {
                refreshCapabilityState()
            }
            isJoystickActive = true
            val now = System.currentTimeMillis()
            // Watchdog: recover immediately if Android/HyperOS dropped a callback
            if (isGestureInFlight && (now - lastDispatchMs) > 650L) {
                isGestureInFlight = false
                activeStroke = null
            }
            if (!isGestureInFlight) {
                dispatchNextJoystickStroke()
            }
        }
    }

    private fun dispatchNextJoystickStroke() {
        if (!isJoystickActive) {
            releaseJoystickInternal()
            return
        }

        val cfg = latestConfig
        val w = latestScreenW
        val h = latestScreenH
        val angle = desiredAngleRad
        val now = System.currentTimeMillis()

        val anchorX = (cfg.joystickAnchorX * w).coerceIn(40f, w - 40f)
        val anchorY = (cfg.joystickAnchorY * h).coerceIn(80f, h - 100f)
        val radius = min(w, h) * cfg.joystickRadiusRatio
        var targetX = (anchorX + cos(angle) * radius).coerceIn(24f, w - 24f)
        var targetY = (anchorY + sin(angle) * radius).coerceIn(60f, h - 60f)

        val useSwipeMode = cfg.joystickStyle == "swipe" || autoSwitchedToSwipe

        if (useSwipeMode) {
            activeStroke = null
            // Clean self-contained drag-and-hold gesture (works on 100% of ROMs including HyperOS!)
            val holdX = (targetX + cos(angle) * 2f).coerceIn(24f, w - 24f)
            val holdY = (targetY + sin(angle) * 2f).coerceIn(60f, h - 60f)
            val swipePath = Path().apply {
                moveTo(anchorX, anchorY)
                lineTo(targetX, targetY)
                lineTo(holdX, holdY)
            }
            val swipeStroke = GestureDescription.StrokeDescription(swipePath, 0L, 280L, false)
            sendStroke(swipeStroke, isContinuation = false, now = now)
            return
        }

        // Continuous 0ms-gap chained stroke (`willContinue = true`)
        val prev = activeStroke
        if (prev != null && (now - joystickHeldSinceMs) > 15_000L) {
            releaseJoystickInternal()
        }

        val currentPrev = activeStroke
        val nextStroke = if (currentPrev == null) {
            val path = Path().apply {
                moveTo(anchorX, anchorY)
                lineTo(targetX, targetY)
            }
            joystickHeldSinceMs = now
            GestureDescription.StrokeDescription(path, 0L, 120L, true)
        } else {
            if (hypot(targetX - lastTouchX, targetY - lastTouchY) < 4f) {
                microJitterSign = -microJitterSign
                targetX = (targetX + microJitterSign * 4.5f).coerceIn(24f, w - 24f)
                targetY = (targetY + microJitterSign * 2.5f).coerceIn(60f, h - 60f)
            }
            val path = Path().apply {
                moveTo(lastTouchX, lastTouchY)
                lineTo(targetX, targetY)
            }
            currentPrev.continueStroke(path, 0L, 120L, true)
        }

        lastTouchX = targetX
        lastTouchY = targetY
        sendStroke(nextStroke, isContinuation = true, now = now)
    }

    private fun sendStroke(
        stroke: GestureDescription.StrokeDescription,
        isContinuation: Boolean,
        now: Long
    ) {
        isGestureInFlight = true
        lastDispatchMs = now
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                isGestureInFlight = false
                gestureOkCount++
                consecutiveContinueCancels = 0
                activeStroke = if (isContinuation) stroke else null
                // Chain IMMEDIATELY with 0ms gap while joystick is active!
                if (isJoystickActive) {
                    dispatchNextJoystickStroke()
                } else {
                    releaseJoystickInternal()
                }
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                isGestureInFlight = false
                activeStroke = null
                gestureFailCount++
                if (isContinuation) {
                    consecutiveContinueCancels++
                    if (consecutiveContinueCancels >= 2) {
                        autoSwitchedToSwipe = true
                    }
                }
                if (isJoystickActive) {
                    mainHandler.postDelayed({ dispatchNextJoystickStroke() }, 40L)
                }
            }
        }, null)

        if (!ok) {
            isGestureInFlight = false
            activeStroke = null
            gestureFailCount++
            if (isContinuation) {
                consecutiveContinueCancels++
                if (consecutiveContinueCancels >= 2) {
                    autoSwitchedToSwipe = true
                }
            }
        }
    }

    fun releaseJoystick() {
        mainHandler.post {
            isJoystickActive = false
            releaseJoystickInternal()
        }
    }

    private fun releaseJoystickInternal() {
        val prev = activeStroke ?: return
        activeStroke = null
        try {
            val path = Path().apply {
                moveTo(lastTouchX, lastTouchY)
                lineTo(lastTouchX, lastTouchY)
            }
            val endStroke = prev.continueStroke(path, 0L, 20L, false)
            val gesture = GestureDescription.Builder().addStroke(endStroke).build()
            dispatchGesture(gesture, null, null)
        } catch (_: Exception) {
        }
        isGestureInFlight = false
    }

    fun tapNorm(xNorm: Float, yNorm: Float, screenW: Int, screenH: Int) {
        if (screenW <= 0 || screenH <= 0) return
        val x = (xNorm * screenW).coerceIn(10f, screenW - 10f)
        val y = (yNorm * screenH).coerceIn(10f, screenH - 10f)

        mainHandler.post {
            isJoystickActive = false
            releaseJoystickInternal()
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 60L, false)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        }
    }

    fun swipeNorm(
        x1Norm: Float,
        y1Norm: Float,
        x2Norm: Float,
        y2Norm: Float,
        screenW: Int,
        screenH: Int,
        durationMs: Long = 260L
    ) {
        if (screenW <= 0 || screenH <= 0) return
        val x1 = (x1Norm * screenW).coerceIn(10f, screenW - 10f)
        val y1 = (y1Norm * screenH).coerceIn(10f, screenH - 10f)
        val x2 = (x2Norm * screenW).coerceIn(10f, screenW - 10f)
        val y2 = (y2Norm * screenH).coerceIn(10f, screenH - 10f)

        mainHandler.post {
            isJoystickActive = false
            releaseJoystickInternal()
            val path = Path().apply {
                moveTo(x1, y1)
                lineTo(x2, y2)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(80L, 900L), false)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        }
    }

    companion object {
        // Ignore Xiaomi HyperOS Game Turbo / SystemUI popups so they never falsely pause the bot!
        private val IGNORED_OVERLAY_PACKAGES = setOf(
            "com.android.systemui",
            "com.miui.securitycenter",
            "com.xiaomi.joyose",
            "com.xiaomi.gamecenter",
            "com.miui.freeform",
            "com.google.android.inputmethod.latin",
            "com.android.inputmethod.latin"
        )

        @Volatile
        var instance: BotAccessibilityService? = null

        @Volatile
        var currentForegroundPackage: String = ""

        @Volatile
        var targetGamePackage: String = "com.vkslrzm.Zombie"

        fun isConnected(): Boolean = instance != null

        fun canDispatchGestures(): Boolean = instance?.refreshCapabilityState() == true
    }
}
