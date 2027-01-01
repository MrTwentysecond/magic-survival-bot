package com.mrtwentysecond.magicsurvivalbot.core

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.mrtwentysecond.magicsurvivalbot.config.BotConfig
import com.mrtwentysecond.magicsurvivalbot.config.NormRect
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min

data class UpgradeChoice(
    val cardIndex: Int,
    val tapX: Float,
    val tapY: Float,
    val reason: String
)

class UpgradeSelector(
    private var config: BotConfig,
    private var planner: UltimatePlanner
) {
    private val recognizer: TextRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    fun update(newConfig: BotConfig, newPlanner: UltimatePlanner) {
        config = newConfig
        planner = newPlanner
    }

    suspend fun readRegionText(bitmap: Bitmap, rect: NormRect): String {
        val w = bitmap.width
        val h = bitmap.height
        val x1 = (rect.x1 * w).toInt().coerceIn(0, max(0, w - 2))
        val y1 = (rect.y1 * h).toInt().coerceIn(0, max(0, h - 2))
        val x2 = (rect.x2 * w).toInt().coerceIn(x1 + 1, w)
        val y2 = (rect.y2 * h).toInt().coerceIn(y1 + 1, h)
        val crop = Bitmap.createBitmap(bitmap, x1, y1, x2 - x1, y2 - y1)
        return try {
            recognizeBitmap(crop)
        } finally {
            crop.recycle()
        }
    }

    private suspend fun recognizeBitmap(crop: Bitmap): String =
        suspendCancellableCoroutine { cont ->
            val image = InputImage.fromBitmap(crop, 0)
            recognizer.process(image)
                .addOnSuccessListener { result ->
                    if (cont.isActive) {
                        val cleaned = result.text
                            .replace(Regex("[^A-Za-z0-9'\\s\\-+:]"), " ")
                            .replace(Regex("\\s+"), " ")
                            .trim()
                        cont.resume(cleaned)
                    }
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume("")
                }
        }

    suspend fun chooseUpgrade(bitmap: Bitmap, state: GameState): UpgradeChoice {
        val texts = ArrayList<String>(config.upgradeCards.size)
        for (card in config.upgradeCards) {
            val titleBox = NormRect(
                card.x1,
                card.y1,
                card.x2,
                card.y1 + (card.y2 - card.y1) * 0.62f
            )
            texts.add(readRegionText(bitmap, titleBox))
        }
        return scoreCardTexts(texts, state)
    }

    fun scoreCardTexts(cardTexts: List<String>, state: GameState): UpgradeChoice {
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

        var bestIdx = -1
        var bestScore = Float.NEGATIVE_INFINITY
        var bestName: String? = null
        var bestForUlt = false
        val avoidedIndices = HashSet<Int>()

        for ((idx, rawText) in cardTexts.withIndex()) {
            val (avoidName, _, avoidRatio) = bestMatch(rawText, avoidList)
            val isAvoided = avoidName != null && avoidRatio >= 0.72f

            val (matchName, pIdx, ratio) = bestMatch(rawText, priorityList)
            val forUlt = matchName != null && matchName.lowercase(Locale.ROOT) in ultLow

            val score = when {
                isAvoided && !forUlt -> {
                    avoidedIndices.add(idx)
                    -100f
                }
                matchName != null -> {
                    val rankScore = (totalPriorities - pIdx) * 10f
                    val ultBonus = if (forUlt) 500f else 0f
                    ultBonus + rankScore + ratio * 5f
                }
                else -> 0f
            }

            if (score > bestScore) {
                bestScore = score
                bestIdx = idx
                bestName = matchName
                bestForUlt = forUlt
            }
        }

        val cards = config.upgradeCards
        val chosenIdx: Int
        val reason: String

        if (bestIdx >= 0 && bestScore > 0f) {
            chosenIdx = bestIdx
            val ultName = planner.activeDetection.targetUltimate?.name
            reason = if (bestForUlt && ultName != null) {
                "Ultimate [$ultName] -> $bestName"
            } else {
                "Prioritas -> $bestName"
            }
        } else {
            val fallback = config.fallbackCardIndex.coerceIn(0, max(0, cards.size - 1))
            val nonAvoided = cardTexts.indices.filter { it !in avoidedIndices }
            chosenIdx = when {
                fallback in nonAvoided -> fallback
                nonAvoided.isNotEmpty() -> nonAvoided.first()
                else -> fallback
            }
            reason = "Fallback kartu #$chosenIdx"
        }

        val box = cards[min(chosenIdx, cards.size - 1)]
        return UpgradeChoice(
            cardIndex = chosenIdx,
            tapX = (box.x1 + box.x2) * 0.5f,
            tapY = (box.y1 + box.y2) * 0.5f,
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
