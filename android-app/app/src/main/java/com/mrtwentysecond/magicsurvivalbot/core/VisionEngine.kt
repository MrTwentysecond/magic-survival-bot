package com.mrtwentysecond.magicsurvivalbot.core

import android.graphics.Bitmap
import android.graphics.Color
import com.mrtwentysecond.magicsurvivalbot.config.BotConfig
import com.mrtwentysecond.magicsurvivalbot.config.NormRect
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class GameState {
    PLAYING,
    LEVEL_UP,
    CHEST_OR_ARTIFACT,
    ULTIMATE_UNLOCK,
    GAME_OVER,
    MAIN_MENU
}

data class DetectedCluster(
    val x: Float,
    val y: Float,
    val distance: Float,
    val weight: Float,
    val count: Int
)

data class FrameAnalysis(
    val state: GameState,
    val width: Int,
    val height: Int,
    val playerX: Float,
    val playerY: Float,
    val enemies: List<DetectedCluster> = emptyList(),
    val orbs: List<DetectedCluster> = emptyList(),
    val combinationReady: Boolean = false
)

/**
 * High-speed pure-Kotlin computer vision engine tuned for Magic Survival on Android.
 * Runs in ~4-8 ms per 360px-wide frame without needing external native OpenCV binaries.
 */
class VisionEngine(private var config: BotConfig) {

    private var pixelBuffer = IntArray(0)

    fun updateConfig(newConfig: BotConfig) {
        config = newConfig
    }

    fun analyze(
        bitmap: Bitmap,
        bannerText: String = "",
        gameOverText: String = ""
    ): FrameAnalysis {
        val w = bitmap.width
        val h = bitmap.height
        val total = w * h
        if (pixelBuffer.size < total) {
            pixelBuffer = IntArray(total)
        }
        bitmap.getPixels(pixelBuffer, 0, w, 0, 0, w, h)

        val px = config.playerCenterX * w
        val py = config.playerCenterY * h

        val state = detectState(pixelBuffer, w, h, bannerText, gameOverText)
        if (state != GameState.PLAYING) {
            val comboReady = if (state == GameState.LEVEL_UP) {
                isMagicCombinationReady(pixelBuffer, w, h)
            } else {
                false
            }
            return FrameAnalysis(
                state = state,
                width = w,
                height = h,
                playerX = px,
                playerY = py,
                combinationReady = comboReady
            )
        }

        val (enemies, orbs) = scanPlayfield(pixelBuffer, w, h, px, py)
        return FrameAnalysis(
            state = GameState.PLAYING,
            width = w,
            height = h,
            playerX = px,
            playerY = py,
            enemies = enemies,
            orbs = orbs
        )
    }

    fun isMagicCombinationReady(pixels: IntArray, w: Int, h: Int): Boolean {
        val x1 = max(0, ((config.magicCombinationButtonX - 0.06f) * w).toInt())
        val x2 = min(w - 1, ((config.magicCombinationButtonX + 0.06f) * w).toInt())
        val y1 = max(0, ((config.magicCombinationButtonY - 0.04f) * h).toInt())
        val y2 = min(h - 1, ((config.magicCombinationButtonY + 0.04f) * h).toInt())
        if (x2 <= x1 || y2 <= y1) return false

        var glowCount = 0
        var totalCount = 0
        val hsv = FloatArray(3)
        for (y in y1..y2 step 2) {
            val row = y * w
            for (x in x1..x2 step 2) {
                totalCount++
                Color.colorToHSV(pixels[row + x], hsv)
                val hue = hsv[0]
                val sat = hsv[1]
                val v = hsv[2]
                // Active Magic Combination pentagram/star glows vivid pink/magenta/red or bright gold
                val isGlow = sat >= 0.45f && v >= 0.55f && (hue >= 275f || hue <= 62f)
                if (isGlow) glowCount++
            }
        }
        return totalCount > 0 && (glowCount.toFloat() / totalCount.toFloat()) >= 0.08f
    }

    private fun detectState(
        pixels: IntArray,
        w: Int,
        h: Int,
        bannerText: String,
        gameOverText: String
    ): GameState {
        val bannerUp = bannerText.uppercase()
        val goUp = gameOverText.uppercase()

        if ("ULTIMATE" in bannerUp || "ULTIMATE" in goUp) {
            return GameState.ULTIMATE_UNLOCK
        }
        if ("GAME OVER" in goUp || "GAME OVER" in bannerUp || "RESULT" in goUp || "RETRY" in goUp) {
            return GameState.GAME_OVER
        }
        if (listOf("ARTIFACT", "TREASURE", "CHEST", "RELIC", "MERCHANT").any { it in bannerUp }) {
            return GameState.CHEST_OR_ARTIFACT
        }
        if (listOf("LEVEL UP", "MAGIC COMBINATION", "COMBINATION", "CHOOSE", "SPECIAL").any { it in bannerUp }) {
            return GameState.LEVEL_UP
        }
        if (listOf("START", "MAGIC SURVIVAL", "TEST SUBJECT", "CLASS").any { it in bannerUp || it in goUp }) {
            return GameState.MAIN_MENU
        }

        // Visual card-border check (works even before OCR runs)
        var strongCards = 0
        for (card in config.upgradeCards) {
            if (cardBorderStrength(pixels, w, h, card) >= 78f) {
                strongCards++
            }
        }
        if (strongCards >= 2) {
            return if (hasGoldBanner(pixels, w, h)) {
                GameState.CHEST_OR_ARTIFACT
            } else {
                GameState.LEVEL_UP
            }
        }

        // Dark result screen heuristic
        val arenaMean = regionMeanLuma(pixels, w, h, 0.15f, 0.25f, 0.85f, 0.72f)
        val confirmMean = regionMeanLuma(pixels, w, h, 0.30f, 0.80f, 0.70f, 0.88f)
        if (arenaMean < 28f && confirmMean > 52f) {
            return GameState.GAME_OVER
        }

        return GameState.PLAYING
    }

    private fun cardBorderStrength(pixels: IntArray, w: Int, h: Int, box: NormRect): Float {
        val x1 = max(0, (box.x1 * w).toInt())
        val y1 = max(0, (box.y1 * h).toInt())
        val x2 = min(w - 1, (box.x2 * w).toInt())
        val y2 = min(h - 1, (box.y2 * h).toInt())
        val rw = x2 - x1
        val rh = y2 - y1
        if (rw < 16 || rh < 16) return 0f

        var borderSum = 0f
        var borderCnt = 0
        for (x in x1..x2 step 3) {
            borderSum += luma(pixels[y1 * w + x]) + luma(pixels[y2 * w + x])
            borderCnt += 2
        }
        for (y in y1..y2 step 3) {
            borderSum += luma(pixels[y * w + x1]) + luma(pixels[y * w + x2])
            borderCnt += 2
        }
        val borderMean = if (borderCnt > 0) borderSum / borderCnt else 0f

        var innerSum = 0f
        var innerCnt = 0
        val padX = max(4, rw / 8)
        val padY = max(4, rh / 5)
        for (y in (y1 + padY)..(y2 - padY) step 4) {
            val row = y * w
            for (x in (x1 + padX)..(x2 - padX) step 4) {
                innerSum += luma(pixels[row + x])
                innerCnt++
            }
        }
        val innerMean = if (innerCnt > 0) innerSum / innerCnt else 0f
        val contrast = max(0f, borderMean - innerMean)
        return borderMean * 0.65f + contrast * 1.15f
    }

    private fun hasGoldBanner(pixels: IntArray, w: Int, h: Int): Boolean {
        val x1 = (0.15f * w).toInt()
        val x2 = (0.85f * w).toInt()
        val y1 = (0.08f * h).toInt()
        val y2 = (0.22f * h).toInt()
        var gold = 0
        var total = 0
        val hsv = FloatArray(3)
        for (y in y1 until y2 step 3) {
            val row = y * w
            for (x in x1 until x2 step 3) {
                total++
                Color.colorToHSV(pixels[row + x], hsv)
                if (hsv[0] in 30f..68f && hsv[1] >= 0.40f && hsv[2] >= 0.45f) {
                    gold++
                }
            }
        }
        return total > 0 && (gold.toFloat() / total.toFloat()) > 0.045f
    }

    private fun regionMeanLuma(
        pixels: IntArray,
        w: Int,
        h: Int,
        x1r: Float,
        y1r: Float,
        x2r: Float,
        y2r: Float
    ): Float {
        val x1 = (x1r * w).toInt().coerceIn(0, w - 1)
        val x2 = (x2r * w).toInt().coerceIn(x1 + 1, w)
        val y1 = (y1r * h).toInt().coerceIn(0, h - 1)
        val y2 = (y2r * h).toInt().coerceIn(y1 + 1, h)
        var sum = 0f
        var cnt = 0
        for (y in y1 until y2 step 5) {
            val row = y * w
            for (x in x1 until x2 step 5) {
                sum += luma(pixels[row + x])
                cnt++
            }
        }
        return if (cnt > 0) sum / cnt else 0f
    }

    /**
     * Single-pass spatial grid detector:
     * - Enemies: vivid red/crimson glowing cores + deep black spiky silhouettes (ignores bright white spells!)
     * - Mana Orbs: bright blue, gold/yellow, magenta/pink, and emerald green glowing dots
     */
    private fun scanPlayfield(
        pixels: IntArray,
        w: Int,
        h: Int,
        px: Float,
        py: Float
    ): Pair<List<DetectedCluster>, List<DetectedCluster>> {
        val topCut = (h * config.hudTopMaskRatio).toInt()
        val bottomCut = (h * (1f - config.hudBottomMaskRatio)).toInt()
        val playerMaskR = min(w, h) * config.playerMaskRadiusRatio
        val playerMaskR2 = playerMaskR * playerMaskR

        val gridCols = 20
        val gridRows = max(24, (gridCols * h) / max(1, w))
        val cellCount = gridCols * gridRows

        val enemyHits = IntArray(cellCount)
        val enemyRedHits = IntArray(cellCount)
        val enemySumX = FloatArray(cellCount)
        val enemySumY = FloatArray(cellCount)

        val orbHits = IntArray(cellCount)
        val orbWeightSum = FloatArray(cellCount)
        val orbSumX = FloatArray(cellCount)
        val orbSumY = FloatArray(cellCount)

        val step = 2
        val invW = gridCols.toFloat() / w.toFloat()
        val invH = gridRows.toFloat() / h.toFloat()

        for (y in topCut until bottomCut step step) {
            val dy = y - py
            val dy2 = dy * dy
            val rowOffset = y * w
            val gy = min(gridRows - 1, (y * invH).toInt())
            val gridRowOffset = gy * gridCols

            for (x in 0 until w step step) {
                val dx = x - px
                if (dx * dx + dy2 <= playerMaskR2) continue

                val c = pixels[rowOffset + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF

                val maxC = max(r, max(g, b))
                val minC = min(r, min(g, b))
                val delta = maxC - minC

                val gx = min(gridCols - 1, (x * invW).toInt())
                val idx = gridRowOffset + gx

                // 1. Check Mana Orbs (vivid cyan/blue, gold/yellow, green rune)
                if (maxC >= 145 && delta >= 70) {
                    // Blue / Cyan mana orb (strong B, lower R)
                    if (b >= 175 && b - r >= 65 && g >= 110) {
                        orbHits[idx]++
                        orbWeightSum[idx] += 1.0f
                        orbSumX[idx] += x.toFloat()
                        orbSumY[idx] += y.toFloat()
                        continue
                    }
                    // Gold / Yellow mana orb or chest (high R & G, low B)
                    if (r >= 190 && g >= 145 && b <= 95 && r - b >= 110) {
                        orbHits[idx]++
                        orbWeightSum[idx] += 1.8f
                        orbSumX[idx] += x.toFloat()
                        orbSumY[idx] += y.toFloat()
                        continue
                    }
                    // Green rune / orb (high G, lower R & B)
                    if (g >= 170 && g - r >= 55 && g - b >= 55) {
                        orbHits[idx]++
                        orbWeightSum[idx] += 1.4f
                        orbSumX[idx] += x.toFloat()
                        orbSumY[idx] += y.toFloat()
                        continue
                    }
                }

                // 2. Check Magic Survival Enemies:
                // (a) Vivid Red / Crimson enemy core (high R, much lower G & B)
                val isRedCore = r >= 135 && r - g >= 68 && r - b >= 68 && g <= 95 && b <= 100
                if (isRedCore) {
                    enemyHits[idx] += 2
                    enemyRedHits[idx]++
                    enemySumX[idx] += x.toFloat()
                    enemySumY[idx] += y.toFloat()
                    continue
                }

                // (b) Deep black spiky enemy silhouette (strictly very dark, never bright Magic Circle lines)
                if (maxC <= 26 && delta <= 16) {
                    enemyHits[idx]++
                    enemySumX[idx] += x.toFloat()
                    enemySumY[idx] += y.toFloat()
                }
            }
        }

        val enemies = ArrayList<DetectedCluster>(32)
        val orbs = ArrayList<DetectedCluster>(32)

        for (i in 0 until cellCount) {
            val eCnt = enemyHits[i]
            val redCnt = enemyRedHits[i]
            // Require either vivid red enemy cores OR dense dark enemy body
            if (redCnt >= 2 || eCnt >= 14) {
                val denom = max(1, eCnt - redCnt)
                val cx = enemySumX[i] / denom
                val cy = enemySumY[i] / denom
                val dist = hypot(cx - px, cy - py)
                val weight = max(1f, sqrt(eCnt / 6f) + redCnt * 0.35f)
                enemies.add(DetectedCluster(cx, cy, dist, weight, eCnt))
            }

            val oCnt = orbHits[i]
            if (oCnt in 2..45) {
                val cx = orbSumX[i] / oCnt
                val cy = orbSumY[i] / oCnt
                val dist = hypot(cx - px, cy - py)
                val avgWeight = orbWeightSum[i] / oCnt
                orbs.add(DetectedCluster(cx, cy, dist, avgWeight, oCnt))
            }
        }

        return enemies to orbs
    }

    private fun luma(color: Int): Float {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return 0.299f * r + 0.587f * g + 0.114f * b
    }
}
