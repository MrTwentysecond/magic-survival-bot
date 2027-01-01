package com.mrtwentysecond.magicsurvivalbot.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.mrtwentysecond.magicsurvivalbot.R
import kotlin.math.abs

class OverlayController(
    private val context: Context,
    private val onTogglePlay: () -> Unit,
    private val onStop: () -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var rootView: View? = null
    private var statusDot: View? = null
    private var tvStatus: TextView? = null
    private var tvSub: TextView? = null
    private var btnToggle: TextView? = null
    private var params: WindowManager.LayoutParams? = null

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    fun show() {
        mainHandler.post {
            if (rootView != null) return@post

            val view = LayoutInflater.from(context).inflate(R.layout.overlay_controls, null)
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 24
                y = 260
            }

            statusDot = view.findViewById(R.id.statusDot)
            tvStatus = view.findViewById(R.id.tvOverlayStatus)
            tvSub = view.findViewById(R.id.tvOverlaySub)
            btnToggle = view.findViewById(R.id.btnTogglePlay)
            val btnStop = view.findViewById<TextView>(R.id.btnStopOverlay)

            btnToggle?.setOnClickListener { onTogglePlay() }
            btnStop.setOnClickListener { onStop() }

            // Allow dragging the floating pill anywhere on screen
            var initX = 0
            var initY = 0
            var touchX = 0f
            var touchY = 0f
            var moved = false

            view.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        initX = lp.x
                        initY = lp.y
                        touchX = event.rawX
                        touchY = event.rawY
                        moved = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchX).toInt()
                        val dy = (event.rawY - touchY).toInt()
                        if (abs(dx) > 6 || abs(dy) > 6) moved = true
                        lp.x = initX + dx
                        lp.y = initY + dy
                        try {
                            windowManager.updateViewLayout(view, lp)
                        } catch (_: Exception) {
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> moved
                    else -> false
                }
            }

            rootView = view
            params = lp
            try {
                windowManager.addView(view, lp)
            } catch (_: Exception) {
                rootView = null
            }
        }
    }

    fun updateStatus(title: String, subtitle: String, isActive: Boolean) {
        mainHandler.post {
            tvStatus?.text = title
            tvSub?.text = subtitle
            btnToggle?.text = if (isActive) "⏸" else "▶"
            val dotColor = if (isActive) Color.parseColor("#10B981") else Color.parseColor("#F59E0B")
            (statusDot?.background as? GradientDrawable)?.setColor(dotColor)
        }
    }

    fun getBoundsNorm(screenW: Int, screenH: Int): com.mrtwentysecond.magicsurvivalbot.config.NormRect? {
        val lp = params ?: return null
        val view = rootView ?: return null
        if (screenW <= 0 || screenH <= 0) return null
        val vw = if (view.width > 0) view.width else (screenW * 0.62f).toInt()
        val vh = if (view.height > 0) view.height else (screenH * 0.065f).toInt()
        val padX = 0.015f
        val padY = 0.012f
        val x1 = (lp.x.toFloat() / screenW - padX).coerceIn(0f, 1f)
        val y1 = (lp.y.toFloat() / screenH - padY).coerceIn(0f, 1f)
        val x2 = ((lp.x + vw).toFloat() / screenW + padX).coerceIn(0f, 1f)
        val y2 = ((lp.y + vh).toFloat() / screenH + padY).coerceIn(0f, 1f)
        return com.mrtwentysecond.magicsurvivalbot.config.NormRect(x1, y1, x2, y2)
    }

    fun hide() {
        mainHandler.post {
            val view = rootView ?: return@post
            try {
                windowManager.removeView(view)
            } catch (_: Exception) {
            }
            rootView = null
            params = null
        }
    }
}
