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
    MAIN_MENU,
    MAP_SELECT,
    PAUSE_STATS
}

data class DetectedCluster(
    val x: Float,
    val y: Float,
    val distance: Float,
    val weight: Float,
    val count: Int,
    val isHealing: Boolean = false
)

data class FrameAnalysis(
    val state: GameState,
    val width: Int,
    val height: Int,
    val playerX: Float,
    val playerY: Float,
    val enemies: List<DetectedCluster> = emptyList(),
    val bullets: List<DetectedCluster> = emptyList(),
    val orbs: List<DetectedCluster> = emptyList(),
    val heroHpRatio: Float? = null,
    val combinationReady: Boolean = false,
    val activeBiome: BiomeType = BiomeType.ASH_GREY,
    val detectedMap: MapInfo? = null
)

/**
 * High-speed pure-Kotlin computer vision engine tuned directly against real
 * Magic Survival POCO F6 gameplay recordings (including dynamic-biome Depths & Terra maps):
 * - Masks out our own Floating Pill overlay so its dark box & red Stop button never cause false alerts
 * - Estimates live median floor RGB & luminance every frame to stay accurate as Depths/Terra change biomes
 * - Detects red-cored enemies, pure-black early enemies, crimson lasers/AoE rings, and mana/healing orbs
 * - Reads live Hero HP bar percentage right below the player sprite
 */
class VisionEngine(private var config: BotConfig) {

    private var pixelBuffer = IntArray(0)

    fun updateConfig(newConfig: BotConfig) {
        config = newConfig
    }

    fun analyze(
        bitmap: Bitmap,
        bannerText: String = "",
        gameOverText: String = "",
        overlayBounds: NormRect? = null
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

        val combinedText = "$bannerText $gameOverText"
        val detectedMap = MapProfile.detectMapFromText(combinedText)
        val state = detectState(pixelBuffer, w, h, bannerText, gameOverText, detectedMap)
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
                combinationReady = comboReady,
                detectedMap = detectedMap
            )
        }

        val hpRatio = readHeroHpBar(pixelBuffer, w, h)
        val scan = scanPlayfield(pixelBuffer, w, h, px, py, overlayBounds)
        return FrameAnalysis(
            state = GameState.PLAYING,
            width = w,
            height = h,
            playerX = px,
            playerY = py,
            enemies = scan.enemies,
            bullets = scan.bullets,
            orbs = scan.orbs,
            heroHpRatio = hpRatio,
            activeBiome = scan.biome,
            detectedMap = detectedMap
        )
    }

    /**
     * Read the bright green or yellow-green horizontal HP bar directly beneath the character sprite.
     * Returns 0.0..1.0 if visible, or null if occluded by spells.
     */
    private fun readHeroHpBar(pixels: IntArray, w: Int, h: Int): Float? {
        val xStart = (0.472f * w).toInt().coerceIn(0, w - 1)
        val xEnd = (0.528f * w).toInt().coerceIn(xStart + 4, w - 1)
        val yStart = (0.518f * h).toInt().coerceIn(0, h - 1)
        val yEnd = (0.542f * h).toInt().coerceIn(yStart + 1, h - 1)

        var bestLitCount = 0
        for (y in yStart..yEnd) {
            val row = y * w
            var lit = 0
            for (x in xStart..xEnd) {
                val c = pixels[row + x]
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                // Matches both bright emerald green (full HP) and yellow-green HP bar
                if (g >= 155 && (g - b) >= 35) {
                    lit++
                }
            }
            if (lit > bestLitCount) {
                bestLitCount = lit
            }
        }

        if (bestLitCount < 3) return null
        val barWidth = max(1f, (xEnd - xStart) * 0.72f)
        return (bestLitCount.toFloat() / barWidth).coerceIn(0.08f, 1.0f)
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
                val isGlow = hsv[1] >= 0.45f && hsv[2] >= 0.55f && (hsv[0] >= 275f || hsv[0] <= 62f)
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
        gameOverText: String,
        detectedMap: MapInfo?
    ): GameState {
        val bannerUp = bannerText.uppercase()
        val goUp = gameOverText.uppercase()

        if ("ULTIMATE" in bannerUp || "ULTIMATE" in goUp) {
            return GameState.ULTIMATE_UNLOCK
        }
        if ("GAME OVER" in goUp || "GAME OVER" in bannerUp || "RESULT" in goUp || "RETRY" in goUp) {
            return GameState.GAME_OVER
        }
        if ("PAUSED" in bannerUp || "STATUS" in bannerUp || "COOLDOWN" in goUp) {
            return GameState.PAUSE_STATS
        }
        if (listOf("ARTIFACT", "TREASURE", "CHEST", "RELIC", "MERCHANT").any { it in bannerUp }) {
            return GameState.CHEST_OR_ARTIFACT
        }
        if (listOf("LEVEL UP", "MAGIC COMBINATION", "COMBINATION", "CHOOSE", "SPECIAL").any { it in bannerUp }) {
            return GameState.LEVEL_UP
        }
        if (
            detectedMap != null ||
            listOf("SELECT AREA", "MAP", "STAGE", "CLEAR TIME", "BEST TIME", "HARD MODE").any { it in bannerUp || it in goUp }
        ) {
            return GameState.MAP_SELECT
        }
        if (listOf("START", "MAGIC SURVIVAL", "TEST SUBJECT", "CLASS").any { it in bannerUp || it in goUp }) {
            return GameState.MAIN_MENU
        }

        // Strict visual card-border check (prevents false LEVEL_UP triggers during bright combat!)
        val marginMean = regionMeanLuma(pixels, w, h, 0.01f, 0.24f, 0.08f, 0.78f)
        if (marginMean < 72f) {
            var strongCards = 0
            for (card in config.upgradeCards) {
                if (cardBorderStrength(pixels, w, h, card) >= 92f) {
                    strongCards++
                }
            }
            if (strongCards >= 3) {
                return if (hasGoldBanner(pixels, w, h)) {
                    GameState.CHEST_OR_ARTIFACT
                } else {
                    GameState.LEVEL_UP
                }
            }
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
        var borderBrightHits = 0
        var borderCnt = 0
        for (x in x1..x2 step 3) {
            val lTop = luma(pixels[y1 * w + x])
            val lBot = luma(pixels[y2 * w + x])
            borderSum += lTop + lBot
            if (lTop > 110f) borderBrightHits++
            if (lBot > 110f) borderBrightHits++
            borderCnt += 2
        }
        for (y in y1..y2 step 3) {
            val lLeft = luma(pixels[y * w + x1])
            val lRight = luma(pixels[y * w + x2])
            borderSum += lLeft + lRight
            if (lLeft > 110f) borderBrightHits++
            if (lRight > 110f) borderBrightHits++
            borderCnt += 2
        }
        val borderMean = if (borderCnt > 0) borderSum / borderCnt else 0f
        val borderCoverage = if (borderCnt > 0) borderBrightHits.toFloat() / borderCnt else 0f
        if (borderCoverage < 0.55f) return 0f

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
        return borderMean * 0.55f + contrast * 1.1f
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

    private data class FloorProfile(
        val bgR: Float,
        val bgG: Float,
        val bgB: Float,
        val bgLuma: Float,
        val biome: BiomeType
    )

    private data class ScanResult(
        val enemies: List<DetectedCluster>,
        val bullets: List<DetectedCluster>,
        val orbs: List<DetectedCluster>,
        val biome: BiomeType
    )

    private fun estimateFloorProfile(
        pixels: IntArray,
        w: Int,
        topCut: Int,
        bottomCut: Int,
        px: Float,
        py: Float,
        playerMaskR2: Float,
        ovX1: Int,
        ovY1: Int,
        ovX2: Int,
        ovY2: Int
    ): FloorProfile {
        val rs = IntArray(400)
        val gs = IntArray(400)
        val bs = IntArray(400)
        val ls = IntArray(400)
        var n = 0
        val stepY = max(12, (bottomCut - topCut) / 18)
        val stepX = max(12, w / 16)

        var y = topCut
        while (y < bottomCut && n < rs.size) {
            val dy = y - py
            val dy2 = dy * dy
            val rowOff = y * w
            var x = 0
            while (x < w && n < rs.size) {
                val inOverlay = x in ovX1..ovX2 && y in ovY1..ovY2
                if (!inOverlay) {
                    val dx = x - px
                    if (dx * dx + dy2 > playerMaskR2) {
                        val c = pixels[rowOff + x]
                        val r = (c shr 16) and 0xFF
                        val g = (c shr 8) and 0xFF
                        val b = c and 0xFF
                        rs[n] = r
                        gs[n] = g
                        bs[n] = b
                        ls[n] = (0.299f * r + 0.587f * g + 0.114f * b).toInt()
                        n++
                    }
                }
                x += stepX
            }
            y += stepY
        }

        if (n < 8) {
            return FloorProfile(110f, 110f, 110f, 110f, BiomeType.ASH_GREY)
        }
        rs.sort(0, n)
        gs.sort(0, n)
        bs.sort(0, n)
        ls.sort(0, n)
        val mid = n / 2
        val bgR = rs[mid].toFloat()
        val bgG = gs[mid].toFloat()
        val bgB = bs[mid].toFloat()
        val bgLuma = ls[mid].toFloat()
        val biome = MapProfile.classifyBiome(bgR, bgG, bgB, bgLuma)
        return FloorProfile(bgR, bgG, bgB, bgLuma, biome)
    }

    private fun scanPlayfield(
        pixels: IntArray,
        w: Int,
        h: Int,
        px: Float,
        py: Float,
        overlayBounds: NormRect?
    ): ScanResult {
        val topCut = (h * config.hudTopMaskRatio).toInt()
        val bottomCut = (h * (1f - config.hudBottomMaskRatio)).toInt()
        val playerMaskR = min(w, h) * config.playerMaskRadiusRatio
        val playerMaskR2 = playerMaskR * playerMaskR

        val ovX1 = if (overlayBounds != null) (overlayBounds.x1 * w).toInt() else -1
        val ovY1 = if (overlayBounds != null) (overlayBounds.y1 * h).toInt() else -1
        val ovX2 = if (overlayBounds != null) (overlayBounds.x2 * w).toInt() else -1
        val ovY2 = if (overlayBounds != null) (overlayBounds.y2 * h).toInt() else -1

        // Dynamic per-frame floor profile for Depths & Terra shifting biomes!
        val floor = estimateFloorProfile(
            pixels, w, topCut, bottomCut, px, py, playerMaskR2, ovX1, ovY1, ovX2, ovY2
        )
        val bgR = floor.bgR
        val bgG = floor.bgG
        val bgB = floor.bgB
        val bgLuma = floor.bgLuma
        val bgRedBias = max(0f, bgR - bgG)

        val gridCols = 18
        val gridRows = max(24, (gridCols * h) / max(1, w))
        val cellCount = gridCols * gridRows

        val redHits = IntArray(cellCount)
        val darkHits = IntArray(cellCount)
        val enemySumX = FloatArray(cellCount)
        val enemySumY = FloatArray(cellCount)

        val bulletHits = IntArray(cellCount)
        val bulletSumX = FloatArray(cellCount)
        val bulletSumY = FloatArray(cellCount)

        val orbHits = IntArray(cellCount)
        val orbWeightSum = FloatArray(cellCount)
        val orbHealHits = IntArray(cellCount)
        val orbSumX = FloatArray(cellCount)
        val orbSumY = FloatArray(cellCount)

        val step = 2
        val invW = gridCols.toFloat() / w.toFloat()
        val invH = gridRows.toFloat() / h.toFloat()

        var totalSampled = 0
        var totalVeryDark = 0
        var totalLumaSum = 0.0

        for (y in topCut until bottomCut step step) {
            val dy = y - py
            val dy2 = dy * dy
            val rowOffset = y * w
            val gy = min(gridRows - 1, (y * invH).toInt())
            val gridRowOffset = gy * gridCols
            val inOverlayY = y in ovY1..ovY2

            for (x in 0 until w step step) {
                if (inOverlayY && x in ovX1..ovX2) continue
                val dx = x - px
                if (dx * dx + dy2 <= playerMaskR2) continue

                totalSampled++
                val c = pixels[rowOffset + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val pixelLuma = 0.299f * r + 0.587f * g + 0.114f * b
                totalLumaSum += pixelLuma

                val maxC = max(r, max(g, b))
                val minC = min(r, min(g, b))
                val delta = maxC - minC

                val gx = min(gridCols - 1, (x * invW).toInt())
                val idx = gridRowOffset + gx

                // 1. Enemy Bullets / Lasers (blazing white core with crimson-red halo within 4px!)
                if (r >= 230 && g >= 210 && b >= 210) {
                    if (hasCrimsonNeighbor(pixels, w, h, x, y)) {
                        bulletHits[idx]++
                        bulletSumX[idx] += x.toFloat()
                        bulletSumY[idx] += y.toFloat()
                        continue
                    }
                }

                // 2. Mana Orbs & Runes (biome-adaptive luminance & channel excess above shifting floor!)
                if (maxC >= 150 && delta >= 65 && pixelLuma >= bgLuma + 18f) {
                    if (b >= 180 && b - r >= 65 && g >= 115 && (b - bgB) >= 40f) {
                        orbHits[idx]++
                        orbWeightSum[idx] += 1.2f
                        orbSumX[idx] += x.toFloat()
                        orbSumY[idx] += y.toFloat()
                        continue
                    }
                    if (r >= 195 && g >= 135 && b <= 95 && r - b >= 110 && (r - bgR) >= 40f) {
                        orbHits[idx]++
                        orbWeightSum[idx] += 2.2f
                        orbSumX[idx] += x.toFloat()
                        orbSumY[idx] += y.toFloat()
                        continue
                    }
                    if (r >= 195 && b >= 190 && g <= 145 && min(r, b) - g >= 58) {
                        orbHits[idx]++
                        orbWeightSum[idx] += 1.7f
                        orbSumX[idx] += x.toFloat()
                        orbSumY[idx] += y.toFloat()
                        continue
                    }
                    if (g >= 175 && g - r >= 55 && g - b >= 55 && (g - bgG) >= 40f) {
                        orbHits[idx]++
                        orbHealHits[idx]++
                        orbWeightSum[idx] += 1.8f
                        orbSumX[idx] += x.toFloat()
                        orbSumY[idx] += y.toFloat()
                        continue
                    }
                }

                // 3. Vivid Red / Crimson enemy core or expanding red warning ring (adaptive vs red floor!)
                if (r >= 150 && r - g >= 75 && r - b >= 75 && g <= 95 && b <= 105 && ((r - g) - bgRedBias) >= 45f) {
                    redHits[idx]++
                    enemySumX[idx] += x.toFloat()
                    enemySumY[idx] += y.toFloat()
                    continue
                }

                // 4. Jet-black enemy body silhouette (contrast-checked against current biome floor!)
                if (maxC <= 26 && delta <= 18) {
                    totalVeryDark++
                    if (bgLuma - pixelLuma >= 28f || bgLuma < 44f) {
                        darkHits[idx]++
                        enemySumX[idx] += x.toFloat()
                        enemySumY[idx] += y.toFloat()
                    }
                }
            }
        }

        val meanLuma = if (totalSampled > 0) (totalLumaSum / totalSampled).toFloat() else 0f
        val darkFrac = if (totalSampled > 0) totalVeryDark.toFloat() / totalSampled.toFloat() else 1f
        // Guard against full-black transition/loading screens (prevents E:716!)
        if (darkFrac > 0.45f || meanLuma < 24f) {
            return ScanResult(emptyList(), emptyList(), emptyList(), floor.biome)
        }

        val allowPureBlackEnemies = bgLuma >= 42f
        val enemies = ArrayList<DetectedCluster>(32)
        val bullets = ArrayList<DetectedCluster>(24)
        val orbs = ArrayList<DetectedCluster>(32)

        for (gy in 0 until gridRows) {
            val rowOff = gy * gridCols
            for (gx in 0 until gridCols) {
                val i = rowOff + gx

                val bCnt = bulletHits[i]
                if (bCnt >= 2) {
                    val cx = bulletSumX[i] / bCnt
                    val cy = bulletSumY[i] / bCnt
                    val dist = hypot(cx - px, cy - py)
                    val wgt = max(2.2f, sqrt(bCnt.toFloat()) * 1.4f)
                    bullets.add(DetectedCluster(cx, cy, dist, wgt, bCnt))
                }

                val rCnt = redHits[i]
                val dCnt = darkHits[i]
                val isEnemy = rCnt >= 2 ||
                    (allowPureBlackEnemies && dCnt in 6..75) ||
                    (dCnt >= 16 && hasNeighborRed(redHits, gridCols, gridRows, gx, gy))

                if (isEnemy) {
                    val totalCnt = rCnt + dCnt
                    if (totalCnt > 0) {
                        val cx = enemySumX[i] / totalCnt
                        val cy = enemySumY[i] / totalCnt
                        val dist = hypot(cx - px, cy - py)
                        if (rCnt >= 5 && dCnt <= 2 && dist < min(w, h) * 0.45f) {
                            bullets.add(DetectedCluster(cx, cy, dist, 2.0f, rCnt))
                        } else {
                            val wgt = max(1f, sqrt(totalCnt / 5f) + rCnt * 0.35f)
                            enemies.add(DetectedCluster(cx, cy, dist, wgt, totalCnt))
                        }
                    }
                }

                val oCnt = orbHits[i]
                if (oCnt in 2..38) {
                    val cx = orbSumX[i] / oCnt
                    val cy = orbSumY[i] / oCnt
                    val dist = hypot(cx - px, cy - py)
                    val avgWeight = orbWeightSum[i] / oCnt
                    orbs.add(DetectedCluster(cx, cy, dist, avgWeight, oCnt, isHealing = orbHealHits[i] >= 2))
                }
            }
        }

        return ScanResult(enemies, bullets, orbs, floor.biome)
    }

    private fun hasCrimsonNeighbor(pixels: IntArray, w: Int, h: Int, x: Int, y: Int): Boolean {
        val offsets = intArrayOf(-4, 4, -2, 2)
        for (d in offsets) {
            val nx = x + d
            if (nx in 0 until w) {
                val c = pixels[y * w + nx]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (r >= 175 && r - g >= 85 && r - b >= 85) return true
            }
            val ny = y + d
            if (ny in 0 until h) {
                val c = pixels[ny * w + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (r >= 175 && r - g >= 85 && r - b >= 85) return true
            }
        }
        return false
    }

    private fun hasNeighborRed(redHits: IntArray, cols: Int, rows: Int, gx: Int, gy: Int): Boolean {
        for (dy in -1..1) {
            val ny = gy + dy
            if (ny !in 0 until rows) continue
            val rOff = ny * cols
            for (dx in -1..1) {
                val nx = gx + dx
                if (nx in 0 until cols && redHits[rOff + nx] >= 2) return true
            }
        }
        return false
    }

    private fun luma(color: Int): Float {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return 0.299f * r + 0.587f * g + 0.114f * b
    }
}
