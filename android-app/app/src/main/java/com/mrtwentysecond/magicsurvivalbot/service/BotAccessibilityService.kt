package com.mrtwentysecond.magicsurvivalbot.service

import android.accessibilityservice.AccessibilityService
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
    private var activeStroke: GestureDescription.StrokeDescription? = null
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var joystickHeldSinceMs = 0L
    private var lastDispatchMs = 0L
    private var isGestureInFlight = false
    private var microJitterSign = 1f

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString().orEmpty()
            if (pkg.isBlank() || pkg == "com.android.systemui") return
            if (pkg != packageName) {
                currentForegroundPackage = pkg
                val target = targetGamePackage
                if (target.isNotBlank() && pkg != target) {
                    releaseJoystick()
                }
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

    /**
     * Smoothly steer the virtual joystick in Magic Survival.
     * Includes a 450ms anti-jam watchdog and guaranteed >=3px micro-motion so
     * Xiaomi HyperOS / Android 14+ never stalls continuous strokes.
     */
    fun steerJoystick(angleRad: Float, config: BotConfig, screenW: Int, screenH: Int, durationMs: Long = 110L) {
        if (screenW <= 0 || screenH <= 0) return

        val anchorX = (config.joystickAnchorX * screenW).coerceIn(24f, screenW - 24f)
        val anchorY = (config.joystickAnchorY * screenH).coerceIn(24f, screenH - 24f)
        val radius = min(screenW, screenH) * config.joystickRadiusRatio
        var targetX = (anchorX + cos(angleRad) * radius).coerceIn(16f, screenW - 16f)
        var targetY = (anchorY + sin(angleRad) * radius).coerceIn(16f, screenH - 16f)

        mainHandler.post {
            val now = System.currentTimeMillis()
            // Watchdog: self-heal if system silently dropped a gesture callback!
            if (isGestureInFlight && (now - lastDispatchMs) > 450L) {
                isGestureInFlight = false
                activeStroke = null
            }
            if (isGestureInFlight) return@post

            // Rapid swipe fallback mode
            if (config.joystickStyle == "swipe") {
                releaseJoystickInternal()
                val swipePath = Path().apply {
                    moveTo(anchorX, anchorY)
                    lineTo(targetX, targetY)
                }
                val swipeStroke = GestureDescription.StrokeDescription(
                    swipePath,
                    0L,
                    durationMs.coerceIn(120L, 260L),
                    false
                )
                dispatchTrackedGesture(swipeStroke, keepStroke = false, now = now)
                return@post
            }

            // Continuous hold mode (willContinue = true)
            val prev = activeStroke
            if (prev != null && (now - joystickHeldSinceMs) > 18_000L) {
                releaseJoystickInternal()
            }

            val currentPrev = activeStroke
            val nextStroke = if (currentPrev == null) {
                val path = Path().apply {
                    moveTo(anchorX, anchorY)
                    lineTo(targetX, targetY)
                }
                joystickHeldSinceMs = now
                GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(70L), true)
            } else {
                // Guarantee >= 3px delta so Android/Unity always processes MOVE events
                if (hypot(targetX - lastTouchX, targetY - lastTouchY) < 3f) {
                    microJitterSign = -microJitterSign
                    targetX = (targetX + microJitterSign * 3.5f).coerceIn(16f, screenW - 16f)
                    targetY = (targetY + microJitterSign * 2.0f).coerceIn(16f, screenH - 16f)
                }
                val path = Path().apply {
                    moveTo(lastTouchX, lastTouchY)
                    lineTo(targetX, targetY)
                }
                currentPrev.continueStroke(path, 0L, durationMs.coerceAtLeast(70L), true)
            }

            lastTouchX = targetX
            lastTouchY = targetY
            dispatchTrackedGesture(nextStroke, keepStroke = true, now = now)
        }
    }

    private fun dispatchTrackedGesture(
        stroke: GestureDescription.StrokeDescription,
        keepStroke: Boolean,
        now: Long
    ) {
        isGestureInFlight = true
        lastDispatchMs = now
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                isGestureInFlight = false
                activeStroke = if (keepStroke) stroke else null
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                isGestureInFlight = false
                activeStroke = null
            }
        }, null)

        if (!ok) {
            isGestureInFlight = false
            activeStroke = null
        }
    }

    fun releaseJoystick() {
        mainHandler.post { releaseJoystickInternal() }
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
            releaseJoystickInternal()
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 55L, false)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        }
    }

    companion object {
        @Volatile
        var instance: BotAccessibilityService? = null

        @Volatile
        var currentForegroundPackage: String = ""

        @Volatile
        var targetGamePackage: String = "com.vkslrzm.Zombie"

        fun isConnected(): Boolean = instance != null
    }
}
