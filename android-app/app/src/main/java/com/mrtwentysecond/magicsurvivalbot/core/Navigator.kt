package com.mrtwentysecond.magicsurvivalbot.core

import com.mrtwentysecond.magicsurvivalbot.config.BotConfig
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

data class SteeringDecision(
    val angleRad: Float,
    val inDanger: Boolean,
    val repulsionMagnitude: Float,
    val attractionMagnitude: Float
)

class Navigator(private var config: BotConfig) {

    private var startTimeMs: Long = System.currentTimeMillis()
    private var lastAngle: Float? = null

    fun updateConfig(newConfig: BotConfig) {
        config = newConfig
    }

    fun reset() {
        startTimeMs = System.currentTimeMillis()
        lastAngle = null
    }

    private fun kitingVector(elapsedSec: Float): Pair<Float, Float> {
        val t = elapsedSec * config.kitingAngularSpeed
        if (config.kitingPattern == "figure8") {
            val dx = cos(t)
            val dy = 2f * cos(2f * t)
            val mag = hypot(dx, dy).takeIf { it > 1e-4f } ?: 1f
            return (dx / mag) to (dy / mag)
        }
        return cos(t) to sin(t)
    }

    private fun smoothAngle(target: Float, alpha: Float): Float {
        val prev = lastAngle
        if (prev == null) {
            lastAngle = target
            return target
        }
        val clamped = alpha.coerceIn(0.05f, 1.0f)
        val diff = atan2(sin(target - prev), cos(target - prev))
        val out = atan2(sin(prev + clamped * diff), cos(prev + clamped * diff))
        lastAngle = out
        return out
    }

    fun computeSteering(
        analysis: FrameAnalysis,
        elapsedSecOverride: Float? = null
    ): SteeringDecision {
        val elapsedSec = elapsedSecOverride ?: ((System.currentTimeMillis() - startTimeMs) / 1000f)
        val minDim = max(1, min(analysis.width, analysis.height)).toFloat()
        val px = analysis.playerX
        val py = analysis.playerY
        val dangerRadius = minDim * config.dangerRadiusRatio

        val (kx, ky) = kitingVector(elapsedSec)

        if (config.movementMode == "kiting_only") {
            val angle = smoothAngle(atan2(ky, kx), config.steeringSmoothing)
            return SteeringDecision(angle, false, 0f, 0f)
        }

        // 1. Enemy repulsion potential field
        var repX = 0f
        var repY = 0f
        var inDanger = false

        for (enemy in analysis.enemies) {
            val dx = px - enemy.x
            val dy = py - enemy.y
            val dist = max(12f, hypot(dx, dy))
            val normDist = dist / minDim

            var force = enemy.weight / (normDist * normDist + 0.015f)
            if (dist <= dangerRadius) {
                inDanger = true
                force *= 2.6f
            }
            repX += (dx / dist) * force
            repY += (dy / dist) * force
        }

        var repMag = hypot(repX, repY)
        if (repMag > 12f) {
            val s = 12f / repMag
            repX *= s
            repY *= s
            repMag = 12f
        }

        // 2. Mana orb attraction potential field
        var attX = 0f
        var attY = 0f
        for (orb in analysis.orbs) {
            val dx = orb.x - px
            val dy = orb.y - py
            val dist = max(12f, hypot(dx, dy))
            val normDist = dist / minDim
            val pull = orb.weight / (normDist + 0.12f)
            attX += (dx / dist) * pull
            attY += (dy / dist) * pull
        }

        var attMag = hypot(attX, attY)
        if (attMag > 6f) {
            val s = 6f / attMag
            attX *= s
            attY *= s
            attMag = 6f
        }

        val orbDamp = if (inDanger) 0.25f else 1.0f
        var vx = repX * config.enemyRepulsionWeight + attX * config.orbAttractionWeight * orbDamp
        var vy = repY * config.enemyRepulsionWeight + attY * config.orbAttractionWeight * orbDamp

        // 3. Blend smooth kiting pattern in hybrid mode (or fallback when clear)
        if (config.movementMode == "hybrid") {
            val kiteW = config.kitingBlendWeight * if (inDanger) 0.35f else 1.0f
            vx += kx * kiteW
            vy += ky * kiteW
        } else if (hypot(vx, vy) < 1e-4f) {
            vx = kx
            vy = ky
        }

        val rawAngle = atan2(vy, vx)
        val alpha = if (inDanger) 0.80f else config.steeringSmoothing
        val finalAngle = smoothAngle(rawAngle, alpha)
        return SteeringDecision(finalAngle, inDanger, repMag, attMag)
    }
}
