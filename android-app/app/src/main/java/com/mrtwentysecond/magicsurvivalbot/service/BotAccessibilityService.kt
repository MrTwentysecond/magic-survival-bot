package com.mrtwentysecond.magicsurvivalbot.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import com.mrtwentysecond.magicsurvivalbot.config.BotConfig
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class BotAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeStroke: GestureDescription.StrokeDescription? = null
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var joystickHeldSinceMs = 0L
    private var isGestureInFlight = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString().orEmpty()
            if (pkg.isBlank() || pkg == "com.android.systemui") return
            // Ignore our own app only when it's just the floating overlay window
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
     * Smoothly steer the floating virtual joystick in Magic Survival using Android's
     * continuous StrokeDescription (`willContinue = true`) so the virtual thumb never lifts!
     */
    fun steerJoystick(angleRad: Float, config: BotConfig, screenW: Int, screenH: Int, durationMs: Long = 115L) {
        if (screenW <= 0 || screenH <= 0) return

        val anchorX = (config.joystickAnchorX * screenW).coerceIn(20f, screenW - 20f)
        val anchorY = (config.joystickAnchorY * screenH).coerceIn(20f, screenH - 20f)
        val radius = min(screenW, screenH) * config.joystickRadiusRatio
        val targetX = (anchorX + cos(angleRad) * radius).coerceIn(16f, screenW - 16f)
        val targetY = (anchorY + sin(angleRad) * radius).coerceIn(16f, screenH - 16f)

        mainHandler.post {
            if (isGestureInFlight) return@post

            val now = System.currentTimeMillis()
            val prev = activeStroke

            // Periodically re-seat touch every 22s so Android doesn't hit max gesture chain limits
            if (prev != null && (now - joystickHeldSinceMs) > 22_000L) {
                releaseJoystickInternal()
            }

            val currentPrev = activeStroke
            val nextStroke = if (currentPrev == null) {
                val path = Path().apply {
                    moveTo(anchorX, anchorY)
                    lineTo(targetX, targetY)
                }
                joystickHeldSinceMs = now
                GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(60L), true)
            } else {
                val path = Path().apply {
                    moveTo(lastTouchX, lastTouchY)
                    // Ensure non-zero move length or slight hold
                    lineTo(targetX, targetY)
                }
                currentPrev.continueStroke(path, 0L, durationMs.coerceAtLeast(60L), true)
            }

            lastTouchX = targetX
            lastTouchY = targetY
            isGestureInFlight = true

            val gesture = GestureDescription.Builder().addStroke(nextStroke).build()
            val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    isGestureInFlight = false
                    activeStroke = nextStroke
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    isGestureInFlight = false
                    activeStroke = null
                }
            }, null)

            if (!dispatched) {
                isGestureInFlight = false
                activeStroke = null
            }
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
