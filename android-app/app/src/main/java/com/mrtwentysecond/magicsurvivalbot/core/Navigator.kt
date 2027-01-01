package com.mrtwentysecond.magicsurvivalbot.core

import com.mrtwentysecond.magicsurvivalbot.config.BotConfig
import kotlin.math.PI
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
    val huntingChest: Boolean,
    val sweepingOrbs: Boolean,
    val repulsionMagnitude: Float,
    val attractionMagnitude: Float
)

/**
 * Purposeful loot-hunting & survival navigation engine:
 * 1. Sidestep imminent enemy bullets/lasers & close collision clusters smoothly
 * 2. Actively hunt on-screen Treasure Chests & off-screen Chest Arrows (zero aimless spinning!)
 * 3. Commit to the richest safe directional sector of Mana Orbs / Healing Runes (eliminates 360° vector cancellation)
 * 4. Fall back to a wide purposeful exploration sweep only when no chests or orbs are visible
 */
class Navigator(private var config: BotConfig) {

    private var startTimeMs: Long = System.currentTimeMillis()
    private var lastAngle: Float? = null
    private var lockedLootAngle: Float? = null
    private var lockedLootUntilMs: Long = 0L

    fun updateConfig(newConfig: BotConfig) {
        config = newConfig
    }

    fun reset() {
        startTimeMs = System.currentTimeMillis()
        lastAngle = null
        lockedLootAngle = null
        lockedLootUntilMs = 0L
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

    private fun angleDeltaAbs(a: Float, b: Float): Float {
        val d = atan2(sin(a - b), cos(a - b))
        return if (d < 0f) -d else d
    }

    fun computeSteering(
        analysis: FrameAnalysis,
        safetyRadiusMultiplier: Float = 1.0f,
        lowHpMode: Boolean = false,
        elapsedSecOverride: Float? = null
    ): SteeringDecision {
        val nowMs = System.currentTimeMillis()
        val elapsedSec = elapsedSecOverride ?: ((nowMs - startTimeMs) / 1000f)
        val minDim = max(1, min(analysis.width, analysis.height)).toFloat()
        val px = analysis.playerX
        val py = analysis.playerY
        val dangerRadius = minDim * config.dangerRadiusRatio * safetyRadiusMultiplier
        val bulletDangerRadius = minDim * (config.dangerRadiusRatio + 0.14f) * safetyRadiusMultiplier

        val (kx, ky) = kitingVector(elapsedSec)

        if (config.movementMode == "kiting_only") {
            val angle = smoothAngle(atan2(ky, kx), config.steeringSmoothing)
            return SteeringDecision(angle, false, false, false, false, 0f, 0f)
        }

        // 1. Enemy Bullet / Laser / Red Warning Ring Evasion (highest survival priority!)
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
                force *= 3.5f
            }

            val ux = dx / dist
            val uy = dy / dist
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

        // 2. Close Enemy Repulsion (focused on real collision zone so Hero still commits to Chests & Orbs!)
        var repX = 0f
        var repY = 0f
        var inDanger = bulletDanger

        for (enemy in analysis.enemies) {
            val dx = px - enemy.x
            val dy = py - enemy.y
            val dist = max(12f, hypot(dx, dy))
            val normDist = dist / minDim

            // Far-away enemies (> 0.45 minDim) exert minimal fear so Hero boldly fetches chests & orbs
            if (normDist > 0.48f) continue

            var force = enemy.weight / (normDist * normDist + 0.022f)
            if (dist <= dangerRadius) {
                inDanger = true
                force *= 2.5f
            }
            repX += (dx / dist) * force
            repY += (dy / dist) * force
        }

        var repMag = hypot(repX, repY)
        if (repMag > 11f) {
            val s = 11f / repMag
            repX *= s
            repY *= s
            repMag = 11f
        }

        // 3. Purposeful Loot Target Selection:
        //    Priority A: On-screen Treasure Chest / Relic Box / Off-Screen Chest Arrow!
        //    Priority B: Densest Safe Mana Orb / Healing Rune Directional Sector (NO 360° cancellation!)
        val prevLocked = if (nowMs <= lockedLootUntilMs) lockedLootAngle else null
        var lootX = 0f
        var lootY = 0f
        var lootMag = 0f
        var huntingChest = false
        var sweepingOrbs = false

        if (analysis.chests.isNotEmpty()) {
            var bestChestScore = Float.NEGATIVE_INFINITY
            var bestChest: DetectedCluster? = null
            for (chest in analysis.chests) {
                val normDist = max(0.05f, chest.distance / minDim)
                val chestAngle = atan2(chest.y - py, chest.x - px)
                val sticky = if (prevLocked != null && angleDeltaAbs(chestAngle, prevLocked) < 0.75f) 1.35f else 1.0f
                val score = (chest.weight * sticky) / (normDist + 0.14f)
                if (score > bestChestScore) {
                    bestChestScore = score
                    bestChest = chest
                }
            }
            if (bestChest != null) {
                val dx = bestChest.x - px
                val dy = bestChest.y - py
                val dist = max(1f, hypot(dx, dy))
                val targetAngle = atan2(dy, dx)
                lockedLootAngle = targetAngle
                lockedLootUntilMs = nowMs + 1300L
                huntingChest = true
                val strength = config.chestAttractionWeight * if (bulletDanger) 0.25f else if (inDanger) 0.80f else 1.35f
                lootX = (dx / dist) * strength
                lootY = (dy / dist) * strength
                lootMag = strength
            }
        }

        if (!huntingChest && analysis.orbs.isNotEmpty()) {
            // 12 directional 30-degree sectors prevent left+right orbs from cancelling to zero!
            val numSectors = 12
            val sectorScore = FloatArray(numSectors)
            val sectorVecX = FloatArray(numSectors)
            val sectorVecY = FloatArray(numSectors)
            val sectorEnemyPenalty = FloatArray(numSectors)

            for (enemy in analysis.enemies) {
                val normDist = enemy.distance / minDim
                if (normDist > 0.36f) continue
                val ang = atan2(enemy.y - py, enemy.x - px)
                val sec = angleToSector(ang, numSectors)
                sectorEnemyPenalty[sec] += enemy.weight / (normDist + 0.12f)
            }

            for (orb in analysis.orbs) {
                val dx = orb.x - px
                val dy = orb.y - py
                val dist = max(10f, hypot(dx, dy))
                val normDist = dist / minDim
                val ang = atan2(dy, dx)
                val sec = angleToSector(ang, numSectors)

                val healBoost = if (lowHpMode && orb.isHealing) 4.0f else if (orb.isHealing) 1.6f else 1.0f
                val closeBonus = if (normDist < 0.38f) 1.8f else 1.0f
                val value = (orb.weight * healBoost * closeBonus) / (normDist + 0.14f)

                sectorScore[sec] += value
                sectorVecX[sec] += (dx / dist) * value
                sectorVecY[sec] += (dy / dist) * value
            }

            var bestSec = -1
            var bestNetScore = 0.05f
            for (s in 0 until numSectors) {
                if (sectorScore[s] <= 0.01f) continue
                // Include 35% of neighboring sectors so wide orb clusters attract strongly
                val left = (s + numSectors - 1) % numSectors
                val right = (s + 1) % numSectors
                val clusterVal = sectorScore[s] + 0.35f * (sectorScore[left] + sectorScore[right])
                val penalty = sectorEnemyPenalty[s] * 0.22f
                val secAngle = ((s + 0.5f) / numSectors) * (2f * PI.toFloat()) - PI.toFloat()
                val sticky = if (prevLocked != null && angleDeltaAbs(secAngle, prevLocked) < 0.80f) 1.40f else 1.0f
                val net = (clusterVal - penalty) * sticky
                if (net > bestNetScore) {
                    bestNetScore = net
                    bestSec = s
                }
            }

            if (bestSec >= 0) {
                val left = (bestSec + numSectors - 1) % numSectors
                val right = (bestSec + 1) % numSectors
                val sx = sectorVecX[bestSec] + 0.35f * (sectorVecX[left] + sectorVecX[right])
                val sy = sectorVecY[bestSec] + 0.35f * (sectorVecY[left] + sectorVecY[right])
                val mag = max(1e-4f, hypot(sx, sy))
                val targetAngle = atan2(sy, sx)
                lockedLootAngle = targetAngle
                lockedLootUntilMs = nowMs + 1050L
                sweepingOrbs = true

                val orbDamp = when {
                    bulletDanger -> 0.20f
                    inDanger -> 0.65f
                    else -> 1.45f
                }
                val strength = config.orbAttractionWeight * orbDamp
                lootX = (sx / mag) * strength
                lootY = (sy / mag) * strength
                lootMag = strength
            }
        }

        // Blend enemy avoidance + purposeful loot pursuit
        // If we are hunting a chest or orb cluster and only lightly threatened, weave around enemies instead of fleeing!
        val enemyScale = when {
            bulletDanger -> config.enemyRepulsionWeight * 1.15f
            inDanger -> config.enemyRepulsionWeight * 0.95f
            huntingChest -> config.enemyRepulsionWeight * 0.40f
            sweepingOrbs -> config.enemyRepulsionWeight * 0.45f
            else -> config.enemyRepulsionWeight * 0.70f
        }

        var vx = bulX * config.bulletRepulsionWeight + repX * enemyScale + lootX
        var vy = bulY * config.bulletRepulsionWeight + repY * enemyScale + lootY

        // 4. Only use gentle wide exploration sweep when NO chests and NO orbs are on screen!
        if (!huntingChest && !sweepingOrbs) {
            if (config.movementMode == "hybrid") {
                val exploreW = if (inDanger) config.kitingBlendWeight else max(0.85f, config.kitingBlendWeight * 4f)
                vx += kx * exploreW
                vy += ky * exploreW
            } else if (hypot(vx, vy) < 1e-4f) {
                vx = kx
                vy = ky
            }
        }

        val rawAngle = atan2(vy, vx)
        val alpha = when {
            bulletDanger -> 0.92f
            inDanger -> 0.80f
            huntingChest -> 0.76f
            else -> config.steeringSmoothing
        }
        val finalAngle = smoothAngle(rawAngle, alpha)
        return SteeringDecision(
            angleRad = finalAngle,
            inDanger = inDanger,
            bulletDanger = bulletDanger,
            huntingChest = huntingChest,
            sweepingOrbs = sweepingOrbs,
            repulsionMagnitude = repMag + bulMag,
            attractionMagnitude = lootMag
        )
    }

    private fun angleToSector(angleRad: Float, numSectors: Int): Int {
        val shifted = angleRad + PI.toFloat() // 0..2PI
        val idx = ((shifted / (2f * PI.toFloat())) * numSectors).toInt()
        return idx.coerceIn(0, numSectors - 1)
    }
}
