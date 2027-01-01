package com.mrtwentysecond.magicsurvivalbot.core

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.mrtwentysecond.magicsurvivalbot.config.BotConfig
import com.mrtwentysecond.magicsurvivalbot.config.NormRect
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min

data class OcrBlock(
    val text: String,
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float
) {
    val centerX: Float get() = (x1 + x2) * 0.5f
    val centerY: Float get() = (y1 + y2) * 0.5f
}

data class UpgradeChoice(
    val cardIndex: Int,
    val tapX: Float,
    val tapY: Float,
    val reason: String
)

class UpgradeSelector(
    private var config: BotConfig,
    private var planner: UltimatePlanner,
    private var advisor: HeroStatAdvisor = HeroStatAdvisor()
) {
    private val recognizer: TextRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    fun update(newConfig: BotConfig, newPlanner: UltimatePlanner, newAdvisor: HeroStatAdvisor = advisor) {
        config = newConfig
        planner = newPlanner
        advisor = newAdvisor
    }

    suspend fun readRegionText(bitmap: Bitmap, rect: NormRect, timeoutMs: Long = 1000L): String {
        val blocks = readOcrBlocks(bitmap, rect, overlayBounds = null, timeoutMs = timeoutMs)
        return blocks.joinToString(" ") { it.text }.trim()
    }

    /**
     * Run on-device ML Kit OCR and return every detected text block with exact normalized
     * screen coordinates, automatically excluding any block overlapping our Floating Pill!
     */
    suspend fun readOcrBlocks(
        bitmap: Bitmap,
        rect: NormRect = NormRect(0.02f, 0.06f, 0.98f, 0.95f),
        overlayBounds: NormRect? = null,
        timeoutMs: Long = 850L
    ): List<OcrBlock> {
        val w = bitmap.width
        val h = bitmap.height
        val x1 = (rect.x1 * w).toInt().coerceIn(0, max(0, w - 2))
        val y1 = (rect.y1 * h).toInt().coerceIn(0, max(0, h - 2))
        val x2 = (rect.x2 * w).toInt().coerceIn(x1 + 1, w)
        val y2 = (rect.y2 * h).toInt().coerceIn(y1 + 1, h)
        val crop = Bitmap.createBitmap(bitmap, x1, y1, x2 - x1, y2 - y1)
        val rawBlocks = try {
            withTimeoutOrNull(timeoutMs) { recognizeBlocks(crop, x1, y1, w, h) } ?: emptyList()
        } finally {
            crop.recycle()
        }
        if (overlayBounds == null) return rawBlocks
        return rawBlocks.filterNot { b ->
            b.centerX in overlayBounds.x1..overlayBounds.x2 &&
                b.centerY in overlayBounds.y1..overlayBounds.y2
        }
    }

    private suspend fun recognizeBlocks(
        crop: Bitmap,
        offsetX: Int,
        offsetY: Int,
        fullW: Int,
        fullH: Int
    ): List<OcrBlock> = suspendCancellableCoroutine { cont ->
        val image = InputImage.fromBitmap(crop, 0)
        recognizer.process(image)
            .addOnSuccessListener { result ->
                if (!cont.isActive) return@addOnSuccessListener
                val invW = 1f / max(1, fullW).toFloat()
                val invH = 1f / max(1, fullH).toFloat()
                val out = ArrayList<OcrBlock>(result.textBlocks.size)
                for (tb in result.textBlocks) {
                    val cleaned = tb.text
                        .replace(Regex("[^A-Za-z0-9'%\\s\\-+.:/]"), " ")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                    if (cleaned.isEmpty()) continue
                    val box = tb.boundingBox
                    if (box != null) {
                        val bx1 = ((offsetX + box.left) * invW).coerceIn(0f, 1f)
                        val by1 = ((offsetY + box.top) * invH).coerceIn(0f, 1f)
                        val bx2 = ((offsetX + box.right) * invW).coerceIn(bx1, 1f)
                        val by2 = ((offsetY + box.bottom) * invH).coerceIn(by1, 1f)
                        out.add(OcrBlock(cleaned, bx1, by1, bx2, by2))
                    } else {
                        out.add(OcrBlock(cleaned, 0.5f, 0.5f, 0.5f, 0.5f))
                    }
                }
                cont.resume(out)
            }
            .addOnFailureListener {
                if (cont.isActive) cont.resume(emptyList())
            }
            .addOnCanceledListener {
                if (cont.isActive) cont.resume(emptyList())
            }
    }

    /**
     * Find a specific UI button (e.g. "ACQUIRE", "CONFIRM", "START", "SELECT", "RETRY")
     * from OCR blocks and return its exact normalized bounding box.
     */
    fun findButtonBlock(
        blocks: List<OcrBlock>,
        keywords: List<String>,
        minY: Float = 0.0f,
        maxY: Float = 1.0f
    ): OcrBlock? {
        val normKeys = keywords.map { it.uppercase(Locale.ROOT) }
        return blocks
            .filter { it.centerY in minY..maxY }
            .firstOrNull { b ->
                val up = b.text.uppercase(Locale.ROOT)
                normKeys.any { key ->
                    up == key || Regex("(^|[^A-Z0-9])${Regex.escape(key)}($|[^A-Z0-9])").containsMatchIn(up)
                }
            }
    }

    /**
     * Find a Test Subject or Class name block on screen using exact/fuzzy matching.
     */
    fun findNamedItemBlock(
        blocks: List<OcrBlock>,
        targetName: String,
        minY: Float = 0.14f,
        maxY: Float = 0.84f
    ): OcrBlock? {
        if (targetName.isBlank()) return null
        val targetLow = targetName.trim().lowercase(Locale.ROOT)
        var bestBlock: OcrBlock? = null
        var bestSim = 0f
        for (b in blocks) {
            if (b.centerY !in minY..maxY) continue
            val low = b.text.lowercase(Locale.ROOT)
            if (Regex("(?<![a-z0-9])${Regex.escape(targetLow)}(?![a-z0-9])").containsMatchIn(low)) {
                return b
            }
            val sim = UltimatePlanner.similarity(targetLow, low)
            if (sim >= 0.78f && sim > bestSim) {
                bestSim = sim
                bestBlock = b
            }
        }
        return bestBlock
    }

    suspend fun chooseUpgrade(
        bitmap: Bitmap,
        state: GameState,
        preScannedBlocks: List<OcrBlock>? = null,
        overlayBounds: NormRect? = null
    ): UpgradeChoice {
        val blocks = preScannedBlocks ?: readOcrBlocks(
            bitmap,
            NormRect(0.03f, 0.14f, 0.97f, 0.90f),
            overlayBounds = overlayBounds,
            timeoutMs = 950L
        )
        val dynamicChoice = chooseFromOcrBlocks(blocks, state)
        if (dynamicChoice != null) {
            return dynamicChoice
        }
        // Fallback: crop the 3 fixed card boxes directly
        val texts = ArrayList<String>(config.upgradeCards.size)
        for (card in config.upgradeCards) {
            texts.add(readRegionText(bitmap, card, timeoutMs = 800L))
        }
        return scoreCardTexts(texts, state)
    }

    /**
     * Cluster real ML Kit OCR blocks vertically into detected Magic / Artifact cards
     * (works for 2, 3, or 4 cards on any phone aspect ratio like POCO F6 20:9!),
     * score them with Ultimate + CDR/CRIT/DMG + HeroStatAdvisor, and return exact tap coords!
     */
    fun chooseFromOcrBlocks(blocks: List<OcrBlock>, state: GameState): UpgradeChoice? {
        val cardBlocks = blocks
            .filter { b ->
                b.centerY in 0.19f..0.82f &&
                    b.centerX in 0.06f..0.94f &&
                    !isHeaderOrFooterNoise(b.text)
            }
            .sortedBy { it.y1 }

        if (cardBlocks.isEmpty()) return null

        // Merge vertically overlapping/adjacent text blocks into distinct horizontal card rows
        val groups = ArrayList<MutableList<OcrBlock>>()
        for (b in cardBlocks) {
            val prevGroup = groups.lastOrNull()
            if (prevGroup == null) {
                groups.add(mutableListOf(b))
            } else {
                val prevMaxY = prevGroup.maxOf { it.y2 }
                val prevMinY = prevGroup.minOf { it.y1 }
                val verticalGap = b.y1 - prevMaxY
                val mergedHeight = max(prevMaxY, b.y2) - prevMinY
                // Same card if vertically close (<= 0.048) AND combined card height stays <= 0.175
                if (verticalGap <= 0.048f && mergedHeight <= 0.175f) {
                    prevGroup.add(b)
                } else {
                    groups.add(mutableListOf(b))
                }
            }
        }

        // Keep at most 4 real card groups
        val validGroups = groups.filter { g -> g.joinToString(" ") { it.text }.length >= 3 }.take(4)
        if (validGroups.isEmpty()) return null

        val cardTexts = validGroups.map { g -> g.joinToString(" ") { it.text } }
        val cardBoxes = validGroups.map { g ->
            NormRect(
                x1 = g.minOf { it.x1 },
                y1 = g.minOf { it.y1 },
                x2 = g.maxOf { it.x2 },
                y2 = g.maxOf { it.y2 }
            )
        }
        return scoreCardTexts(cardTexts, state, cardBoxes)
    }

    private fun isHeaderOrFooterNoise(text: String): Boolean {
        val up = text.uppercase(Locale.ROOT).trim()
        return up in setOf(
            "LEVEL UP", "MAGIC", "ARTIFACT", "TREASURE", "CHEST", "RELIC",
            "RETRIEVE MANA", "MANA RETRIEVAL", "ACQUIRE", "OBTAIN", "CONFIRM",
            "SELECT", "OK", "CLOSE", "SKIP", "REROLL", "COMBINATION"
        ) || up.startsWith("RETRIEVE MANA")
    }

    fun scoreCardTexts(
        cardTexts: List<String>,
        state: GameState,
        customBoxes: List<NormRect>? = null
    ): UpgradeChoice {
        val ultBoost = if (state == GameState.CHEST_OR_ARTIFACT) {
            emptyList()
        } else {
            planner.getDynamicPriorityBoost()
        }
        val ultLow = ultBoost.map { it.lowercase(Locale.ROOT) }.toSet()

        val priorityList = if (state == GameState.CHEST_OR_ARTIFACT) {
            config.artifactPriority
        } else {
            buildList {
                addAll(ultBoost)
                for (item in config.magicPriority) {
                    if (item.lowercase(Locale.ROOT) !in ultLow) add(item)
                }
            }
        }

        val avoidList = config.avoidList.filter { it.lowercase(Locale.ROOT) !in ultLow }
        val totalPriorities = max(1, priorityList.size)
        val tacticalWeights = advisor.evaluateNeeds(
            strategy = config.upgradeStrategy,
            prioritizeCdrCritDmg = config.prioritizeCdrCritDmg,
            adaptiveEnabled = config.adaptiveHeroStats
        )

        var bestIdx = -1
        var bestScore = Float.NEGATIVE_INFINITY
        var bestReason = ""
        val avoidedIndices = HashSet<Int>()

        for ((idx, rawText) in cardTexts.withIndex()) {
            val (avoidName, _, avoidRatio) = bestMatch(rawText, avoidList)
            val isAvoided = avoidName != null && avoidRatio >= 0.72f

            val (matchName, pIdx, ratio) = bestMatch(rawText, priorityList)
            val forUlt = matchName != null && matchName.lowercase(Locale.ROOT) in ultLow

            // Tactical Hero Stat Advisor bonus (CDR > CRIT > Damage, or Survival/Speed when low HP!)
            val (tacticalBonus, tacticalTag) = advisor.scoreCardDescription(rawText, tacticalWeights)

            val baseScore = when {
                isAvoided && !forUlt && tacticalBonus < 240f -> {
                    avoidedIndices.add(idx)
                    -100f
                }
                matchName != null -> {
                    val rankScore = (totalPriorities - pIdx) * 8f
                    val ultBonus = if (forUlt) 520f else 0f
                    ultBonus + rankScore + ratio * 5f
                }
                else -> 0f
            }

            val totalScore = if (baseScore < 0f) baseScore else baseScore + tacticalBonus

            if (totalScore > bestScore) {
                bestScore = totalScore
                bestIdx = idx
                val ultName = planner.activeDetection.targetUltimate?.name
                bestReason = when {
                    forUlt && ultName != null -> "Ult[$ultName] -> $matchName"
                    tacticalTag.isNotEmpty() && matchName != null -> "$tacticalTag ($matchName)"
                    tacticalTag.isNotEmpty() -> "Fokus $tacticalTag"
                    matchName != null -> "Prioritas -> $matchName"
                    else -> ""
                }
            }
        }

        val boxes = if (!customBoxes.isNullOrEmpty()) customBoxes else config.upgradeCards
        val chosenIdx: Int
        val reason: String

        if (bestIdx >= 0 && bestScore > 0f) {
            chosenIdx = bestIdx
            reason = bestReason.ifEmpty { "Kartu #${chosenIdx + 1}" }
        } else {
            val fallback = config.fallbackCardIndex.coerceIn(0, max(0, boxes.size - 1))
            val nonAvoided = cardTexts.indices.filter { it !in avoidedIndices }
            chosenIdx = when {
                fallback in nonAvoided -> fallback
                nonAvoided.isNotEmpty() -> nonAvoided.first()
                else -> fallback
            }
            reason = "Fallback #${chosenIdx + 1}"
        }

        val box = boxes[min(chosenIdx, boxes.size - 1)]
        // Tap slightly toward horizontal center (0.50f) and exact vertical center of the detected card!
        val tapX = ((box.x1 + box.x2) * 0.5f).coerceIn(0.25f, 0.75f)
        val tapY = ((box.y1 + box.y2) * 0.5f).coerceIn(0.20f, 0.82f)
        return UpgradeChoice(
            cardIndex = chosenIdx,
            tapX = tapX,
            tapY = tapY,
            reason = reason
        )
    }

    private fun bestMatch(text: String, targets: List<String>, cutoff: Float = 0.58f): Triple<String?, Int, Float> {
        if (text.isBlank() || targets.isEmpty()) return Triple(null, -1, 0f)
        val low = text.lowercase(Locale.ROOT)
        for ((idx, name) in targets.withIndex()) {
            if (name.lowercase(Locale.ROOT) in low) {
                return Triple(name, idx, 1f)
            }
        }

        val words = low.split(" ")
        val windows = ArrayList<String>().apply { add(low) }
        for (size in 1..3) {
            for (start in 0..(words.size - size)) {
                windows.add(words.subList(start, start + size).joinToString(" "))
            }
        }

        var bestName: String? = null
        var bestIdx = -1
        var bestSim = 0f
        for ((idx, name) in targets.withIndex()) {
            val nLow = name.lowercase(Locale.ROOT)
            for (w in windows) {
                val sim = UltimatePlanner.similarity(nLow, w)
                if (sim >= cutoff && sim > bestSim) {
                    bestSim = sim
                    bestName = name
                    bestIdx = idx
                }
            }
        }
        return Triple(bestName, bestIdx, bestSim)
    }

    fun close() {
        try {
            recognizer.close()
        } catch (_: Exception) {
        }
    }
}
