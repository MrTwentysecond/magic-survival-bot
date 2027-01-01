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
    val bulletDanger: Boolean,
    val sweepingOrbs: Boolean,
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
        val clamped = alpha.coerceIn(0.08f, 1.0f)
        val diff = atan2(sin(target - prev), cos(target - prev))
        val out = atan2(sin(prev + clamped * diff), cos(prev + clamped * diff))
        lastAngle = out
        return out
    }

    fun computeSteering(
        analysis: FrameAnalysis,
        safetyRadiusMultiplier: Float = 1.0f,
        lowHpMode: Boolean = false,
        elapsedSecOverride: Float? = null
    ): SteeringDecision {
        val elapsedSec = elapsedSecOverride ?: ((System.currentTimeMillis() - startTimeMs) / 1000f)
        val minDim = max(1, min(analysis.width, analysis.height)).toFloat()
        val px = analysis.playerX
        val py = analysis.playerY
        val dangerRadius = minDim * config.dangerRadiusRatio * safetyRadiusMultiplier
        val bulletDangerRadius = minDim * (config.dangerRadiusRatio + 0.14f) * safetyRadiusMultiplier

        val (kx, ky) = kitingVector(elapsedSec)

        if (config.movementMode == "kiting_only") {
            val angle = smoothAngle(atan2(ky, kx), config.steeringSmoothing)
            return SteeringDecision(angle, false, false, false, 0f, 0f)
        }

        // 1. Enemy Bullet / Laser / Red Warning Ring Evasion (highest priority + perpendicular sidestep!)
        var bulX = 0f
        var bulY = 0f
        var bulletDanger = false

        for (bullet in analysis.bullets) {
            val dx = px - bullet.x
            val dy = py - bullet.y
            val dist = max(10f, hypot(dx, dy))
            val normDist = dist / minDim

            var force = bullet.weight / (normDist * normDist + 0.010f)
            if (dist <= bulletDangerRadius) {
                bulletDanger = true
                force *= 3.4f
            }

            // Combine radial push-away (70%) + perpendicular sidestep (30%) so Hero steps OUT of laser beam line!
            val ux = dx / dist
            val uy = dy / dist
            // Pick perpendicular side aligned with current kiting direction for smooth circling
            val perp1X = -uy
            val perp1Y = ux
            val dot = perp1X * kx + perp1Y * ky
            val sx = if (dot >= 0f) perp1X else -perp1X
            val sy = if (dot >= 0f) perp1Y else -perp1Y

            bulX += (ux * 0.72f + sx * 0.28f) * force
            bulY += (uy * 0.72f + sy * 0.28f) * force
        }

        var bulMag = hypot(bulX, bulY)
        if (bulMag > 16f) {
            val s = 16f / bulMag
            bulX *= s
            bulY *= s
            bulMag = 16f
        }

        // 2. Enemy Monster Cluster Repulsion
        var repX = 0f
        var repY = 0f
        var inDanger = bulletDanger

        for (enemy in analysis.enemies) {
            val dx = px - enemy.x
            val dy = py - enemy.y
            val dist = max(12f, hypot(dx, dy))
            val normDist = dist / minDim

            var force = enemy.weight / (normDist * normDist + 0.016f)
            if (dist <= dangerRadius) {
                inDanger = true
                force *= 2.8f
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

        // 3. Active Mana Orb & Healing Rune Sweeping!
        var attX = 0f
        var attY = 0f
        var nearestSafeOrbDist = Float.MAX_VALUE

        for (orb in analysis.orbs) {
            val dx = orb.x - px
            val dy = orb.y - py
            val dist = max(10f, hypot(dx, dy))
            val normDist = dist / minDim

            // Skip orbs sitting right on top of a close enemy cluster
            val blockedByEnemy = analysis.enemies.any { e ->
                hypot(e.x - orb.x, e.y - orb.y) < minDim * 0.11f
            }
            if (blockedByEnemy && !orb.isHealing) continue

            val healBoost = if (lowHpMode && orb.isHealing) 3.5f else 1.0f
            val closeBonus = if (dist < minDim * 0.42f) 1.65f else 1.0f
            val pull = (orb.weight * healBoost * closeBonus) / (normDist * normDist + 0.05f)
            attX += (dx / dist) * pull
            attY += (dy / dist) * pull
            if (dist < nearestSafeOrbDist) nearestSafeOrbDist = dist
        }

        var attMag = hypot(attX, attY)
        if (attMag > 10f) {
            val s = 10f / attMag
            attX *= s
            attY *= s
            attMag = 10f
        }

        // When NOT in immediate danger, actively pursue mana orbs strongly!
        val orbDamp = when {
            bulletDanger -> 0.15f
            inDanger -> 0.35f
            else -> 1.35f
        }
        val sweepingOrbs = !inDanger && attMag > 0.6f

        var vx = bulX * config.bulletRepulsionWeight +
            repX * config.enemyRepulsionWeight +
            attX * config.orbAttractionWeight * orbDamp
        var vy = bulY * config.bulletRepulsionWeight +
            repY * config.enemyRepulsionWeight +
            attY * config.orbAttractionWeight * orbDamp

        // 4. Blend light kiting vector only when clear or to break ties
        if (config.movementMode == "hybrid") {
            val kiteW = when {
                bulletDanger -> 0.08f
                inDanger -> config.kitingBlendWeight * 0.35f
                sweepingOrbs -> config.kitingBlendWeight * 0.40f
                else -> config.kitingBlendWeight
            }
            vx += kx * kiteW
            vy += ky * kiteW
        } else if (hypot(vx, vy) < 1e-4f) {
            vx = kx
            vy = ky
        }

        val rawAngle = atan2(vy, vx)
        val alpha = when {
            bulletDanger -> 0.92f
            inDanger -> 0.82f
            else -> config.steeringSmoothing
        }
        val finalAngle = smoothAngle(rawAngle, alpha)
        return SteeringDecision(
            angleRad = finalAngle,
            inDanger = inDanger,
            bulletDanger = bulletDanger,
            sweepingOrbs = sweepingOrbs,
            repulsionMagnitude = repMag + bulMag,
            attractionMagnitude = attMag
        )
    }
}
