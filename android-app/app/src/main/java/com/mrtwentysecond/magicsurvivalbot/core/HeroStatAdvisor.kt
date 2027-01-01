package com.mrtwentysecond.magicsurvivalbot.core

import java.util.Locale

data class HeroStatsSnapshot(
    val hpRatio: Float = 1.0f,         // Live 0.0..1.0 read from in-game Hero HP bar
    val cooldownReductionPct: Float? = null, // e.g. 42.0 for -42% cooldown
    val critRatePct: Float? = null,          // e.g. 35.0 for 35% crit rate
    val critMultiplierPct: Float? = null,    // e.g. 260.0
    val atkValue: Float? = null,             // e.g. 320
    val damageReductionPct: Float? = null,   // e.g. 30.0
    val evasionPct: Float? = null,           // e.g. 25.0
    val moveSpeed: Float? = null,            // e.g. 135
    val recentHitCount: Int = 0,             // HP drops detected recently
    val avgEnemyPressure: Float = 0f,        // rolling enemy cluster density
    val avgBulletPressure: Float = 0f        // rolling enemy bullet/laser density
)

data class TacticalWeights(
    val cdrWeight: Float,
    val critWeight: Float,
    val damageWeight: Float,
    val survivalWeight: Float,
    val mobilityWeight: Float,
    val safetyRadiusMultiplier: Float,
    val reasonTag: String
)

/**
 * Reads live Hero stats (both from the visual HP bar every frame and OCR text when on
 * Status/Pause/Upgrade screens) and dynamically advises what the Hero needs most to
 * survive incoming attacks and maximize DPS (Cooldown -> CRIT Rate -> Damage).
 */
class HeroStatAdvisor {

    var stats: HeroStatsSnapshot = HeroStatsSnapshot()
        private set

    private var prevHpRatio: Float = 1.0f
    private var hitDecayCounter: Int = 0

    fun updateLiveTelemetry(
        hpRatio: Float?,
        enemyCount: Int,
        bulletCount: Int
    ) {
        var hits = stats.recentHitCount
        val validHp = hpRatio?.coerceIn(0.05f, 1.0f) ?: stats.hpRatio

        // Detect taking damage (HP dropped by >= 4%)
        if (hpRatio != null && (prevHpRatio - validHp) >= 0.04f) {
            hits = (hits + 1).coerceAtMost(10)
            hitDecayCounter = 0
        } else {
            hitDecayCounter++
            if (hitDecayCounter >= 45 && hits > 0) {
                hits--
                hitDecayCounter = 0
            }
        }
        prevHpRatio = validHp

        val alpha = 0.15f
        val nextEnemyP = stats.avgEnemyPressure * (1f - alpha) + enemyCount * alpha
        val nextBulletP = stats.avgBulletPressure * (1f - alpha) + bulletCount * alpha

        stats = stats.copy(
            hpRatio = validHp,
            recentHitCount = hits,
            avgEnemyPressure = nextEnemyP,
            avgBulletPressure = nextBulletP
        )
    }

    /**
     * Parse Hero statistics from OCR text (Pause screen / Character info / Status panel).
     */
    fun updateFromStatsOcr(ocrText: String) {
        if (ocrText.isBlank()) return

        val cdr = extractStat(ocrText, listOf("cooldown", "cdr", "magic cooldown"))
        val crit = extractStat(ocrText, listOf("crit rate", "critical rate", "critical", "crit"))
        val critDmg = extractStat(ocrText, listOf("crit multiplier", "critical multiplier", "crit dmg"))
        val atk = extractStat(ocrText, listOf("atk", "attack", "magic damage"))
        val dr = extractStat(ocrText, listOf("damage reduction", "damage taken", "dmg reduction"))
        val eva = extractStat(ocrText, listOf("evasion", "dodge"))
        val spd = extractStat(ocrText, listOf("movement speed", "move speed", "speed"))

        stats = stats.copy(
            cooldownReductionPct = cdr ?: stats.cooldownReductionPct,
            critRatePct = crit ?: stats.critRatePct,
            critMultiplierPct = critDmg ?: stats.critMultiplierPct,
            atkValue = atk ?: stats.atkValue,
            damageReductionPct = dr ?: stats.damageReductionPct,
            evasionPct = eva ?: stats.evasionPct,
            moveSpeed = spd ?: stats.moveSpeed
        )
    }

    private fun extractStat(text: String, labels: List<String>): Float? {
        for (label in labels) {
            val regex = Regex(
                "${Regex.escape(label)}[^0-9\\-+]{0,12}[+\\-]?\\s*(\\d+(?:\\.\\d+)?)",
                RegexOption.IGNORE_CASE
            )
            val m = regex.find(text)
            if (m != null) {
                val parsed = m.groupValues[1].toFloatOrNull()
                if (parsed != null) return parsed
            }
        }
        return null
    }

    /**
     * Compute adaptive weights for card selection and evasion based on current Hero stats & strategy.
     */
    fun evaluateNeeds(strategy: String, prioritizeCdrCritDmg: Boolean, adaptiveEnabled: Boolean): TacticalWeights {
        if (strategy == "survival_first") {
            return TacticalWeights(
                cdrWeight = 160f,
                critWeight = 110f,
                damageWeight = 110f,
                survivalWeight = 320f,
                mobilityWeight = 240f,
                safetyRadiusMultiplier = 1.25f,
                reasonTag = "Bertahan"
            )
        }

        // Base offense priorities requested: Decrease Cooldown > CRIT Rate > Damage
        var cdrW = if (prioritizeCdrCritDmg) 280f else 120f
        var critW = if (prioritizeCdrCritDmg) 240f else 100f
        var dmgW = if (prioritizeCdrCritDmg) 210f else 100f
        var survW = 75f
        var mobW = 90f
        var radiusMult = 1.0f
        var tag = "CDR/CRIT/DMG"

        if (!adaptiveEnabled || strategy == "offense_cdr_crit_dmg") {
            return TacticalWeights(cdrW, critW, dmgW, survW, mobW, radiusMult, tag)
        }

        val s = stats

        // 1. Critical survival check: low HP or taking repeated hits!
        if (s.hpRatio < 0.48f || s.recentHitCount >= 3) {
            survW = 360f
            mobW = 260f
            cdrW = 250f // CDR also helps Shield/Cloaking/Freeze recover faster
            radiusMult = 1.30f
            tag = "DARURAT HP ${(s.hpRatio * 100).toInt()}%"
        } else if (s.hpRatio < 0.70f || s.avgBulletPressure >= 3.0f || s.avgEnemyPressure >= 22f) {
            // Moderate combat pressure -> boost mobility/evasion/freeze alongside CDR
            survW = 195f
            mobW = 205f
            radiusMult = 1.15f
            tag = "Siaga (HP ${(s.hpRatio * 100).toInt()}%)"
        }

        // 2. Stat-gap reasoning from Hero Status OCR
        s.cooldownReductionPct?.let { cdr ->
            if (cdr < 45f) {
                cdrW += 80f
                if (tag == "CDR/CRIT/DMG") tag = "Butuh CDR (${cdr.toInt()}%)"
            } else if (cdr >= 62f) {
                cdrW -= 55f // Already high CDR -> shift toward CRIT/DMG
            }
        }

        s.critRatePct?.let { crit ->
            if (crit < 55f) {
                critW += 65f
                if (tag == "CDR/CRIT/DMG") tag = "Butuh CRIT (${crit.toInt()}%)"
            } else if (crit >= 90f) {
                critW -= 80f // Near crit cap -> favor Damage / CDR
                dmgW += 50f
            }
        }

        s.moveSpeed?.let { spd ->
            if (spd < 125f && s.avgBulletPressure >= 1.5f) {
                mobW += 95f
            }
        }

        s.damageReductionPct?.let { dr ->
            if (dr < 25f && s.hpRatio < 0.75f) {
                survW += 70f
            }
        }

        return TacticalWeights(cdrW, critW, dmgW, survW, mobW, radiusMult, tag)
    }

    /**
     * Score an upgrade/artifact card's full OCR text (title + description) against tactical needs.
     * Returns (bonusScore, matchedCategoryLabel).
     */
    fun scoreCardDescription(fullText: String, weights: TacticalWeights): Pair<Float, String> {
        if (fullText.isBlank()) return 0f to ""
        val low = fullText.lowercase(Locale.ROOT)

        var score = 0f
        val matchedTags = ArrayList<String>(3)

        if (CDR_KEYWORDS.any { it in low }) {
            score += weights.cdrWeight
            matchedTags.add("CDR")
        }
        if (CRIT_KEYWORDS.any { it in low }) {
            score += weights.critWeight
            matchedTags.add("CRIT")
        }
        if (DAMAGE_KEYWORDS.any { it in low }) {
            score += weights.damageWeight
            matchedTags.add("DMG")
        }
        if (SURVIVAL_KEYWORDS.any { it in low }) {
            score += weights.survivalWeight
            matchedTags.add("SURV")
        }
        if (MOBILITY_KEYWORDS.any { it in low }) {
            score += weights.mobilityWeight
            matchedTags.add("SPD")
        }

        return score to matchedTags.joinToString("+")
    }

    companion object {
        val CDR_KEYWORDS = listOf(
            "cooldown", "fast casting", "accelerator", "ouroboros", "black cat",
            "hourglass", "cast speed", "interval", "magic circle", "unleash mana"
        )
        val CRIT_KEYWORDS = listOf(
            "crit", "critical", "snipe", "widowmaker", "joker", "ballista",
            "radar", "target", "clover", "executioner", "assassination"
        )
        val DAMAGE_KEYWORDS = listOf(
            "damage", "atk", "attack", "amplify", "intelligence", "titan",
            "gaia", "magic sword", "dragon", "uranium", "dna", "desperado",
            "eclipse", "power", "projectile", "size"
        )
        val SURVIVAL_KEYWORDS = listOf(
            "max hp", "hp recovery", "recover", "heal", "vitality", "shield",
            "damage taken", "damage reduction", "barrier", "force field",
            "organic shield", "aegis", "holy chest", "freeze", "stun", "clockwork",
            "frost nova", "invincible", "revive", "guardian"
        )
        val MOBILITY_KEYWORDS = listOf(
            "movement speed", "move speed", "haste", "evasion", "dodge",
            "broom", "jet engine", "wraith", "spiderweb", "cloaking", "mirage"
        )
    }
}
