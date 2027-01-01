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
        val w = bitmap.width
        val h = bitmap.height
        val x1 = (rect.x1 * w).toInt().coerceIn(0, max(0, w - 2))
        val y1 = (rect.y1 * h).toInt().coerceIn(0, max(0, h - 2))
        val x2 = (rect.x2 * w).toInt().coerceIn(x1 + 1, w)
        val y2 = (rect.y2 * h).toInt().coerceIn(y1 + 1, h)
        val crop = Bitmap.createBitmap(bitmap, x1, y1, x2 - x1, y2 - y1)
        return try {
            withTimeoutOrNull(timeoutMs) { recognizeBitmap(crop) } ?: ""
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
                            .replace(Regex("[^A-Za-z0-9'%\\s\\-+:]"), " ")
                            .replace(Regex("\\s+"), " ")
                            .trim()
                        cont.resume(cleaned)
                    }
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume("")
                }
                .addOnCanceledListener {
                    if (cont.isActive) cont.resume("")
                }
        }

    suspend fun chooseUpgrade(bitmap: Bitmap, state: GameState): UpgradeChoice {
        val texts = ArrayList<String>(config.upgradeCards.size)
        for (card in config.upgradeCards) {
            // Read FULL card (title + description!) so we detect Cooldown/CRIT/Damage/Survival effects
            texts.add(readRegionText(bitmap, card, timeoutMs = 1100L))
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

        val cards = config.upgradeCards
        val chosenIdx: Int
        val reason: String

        if (bestIdx >= 0 && bestScore > 0f) {
            chosenIdx = bestIdx
            reason = bestReason.ifEmpty { "Kartu #$chosenIdx" }
        } else {
            val fallback = config.fallbackCardIndex.coerceIn(0, max(0, cards.size - 1))
            val nonAvoided = cardTexts.indices.filter { it !in avoidedIndices }
            chosenIdx = when {
                fallback in nonAvoided -> fallback
                nonAvoided.isNotEmpty() -> nonAvoided.first()
                else -> fallback
            }
            reason = "Fallback #$chosenIdx"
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
