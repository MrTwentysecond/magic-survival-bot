package com.mrtwentysecond.magicsurvivalbot.config

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class NormRect(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float
)

data class BotConfig(
    val targetPackage: String = "com.vkslrzm.Zombie",
    val targetMap: String = "auto", // auto | depths | terra | terra_hard | artificial_ecosystem | other
    val autoSelectTargetMap: Boolean = true,
    val autoSelectSubjectClass: Boolean = true,
    val autoLaunchGame: Boolean = true,
    val pauseOutsideGame: Boolean = true,
    val movementMode: String = "hybrid", // hybrid | cv_only | kiting_only
    val kitingPattern: String = "circle", // circle | figure8
    val joystickStyle: String = "continuous", // continuous | swipe
    val upgradeStrategy: String = "adaptive", // adaptive | offense_cdr_crit_dmg | survival_first
    val prioritizeCdrCritDmg: Boolean = true,
    val adaptiveHeroStats: Boolean = true,
    val kitingAngularSpeed: Float = 0.42f,
    val kitingBlendWeight: Float = 0.08f,
    val playerCenterX: Float = 0.50f,
    val playerCenterY: Float = 0.50f,
    val joystickAnchorX: Float = 0.50f,
    val joystickAnchorY: Float = 0.835f,
    val joystickRadiusRatio: Float = 0.145f,
    val steeringSmoothing: Float = 0.72f,
    val dangerRadiusRatio: Float = 0.21f,
    val enemyRepulsionWeight: Float = 2.9f,
    val bulletRepulsionWeight: Float = 5.6f,
    val orbAttractionWeight: Float = 3.8f,
    val chestAttractionWeight: Float = 6.2f,
    val analysisWidth: Int = 360,
    val loopIntervalMs: Long = 90L,
    val hudTopMaskRatio: Float = 0.11f,
    val hudBottomMaskRatio: Float = 0.05f,
    val playerMaskRadiusRatio: Float = 0.075f,
    val autoPickUpgrade: Boolean = true,
    val autoRestart: Boolean = true,
    val preferMagicCombination: Boolean = true,
    val autoTriggerCombinationButton: Boolean = true,
    val ultimateEnabled: Boolean = true,
    val autoDetectUltimateFromScreen: Boolean = true,
    val subject: String = "auto",
    val className: String = "auto",
    val preferredUltimate: String = "",
    val autoPrioritizeOvermindDem: Boolean = false,
    val fallbackCardIndex: Int = 0,
    val magicPriority: List<String> = DEFAULT_MAGIC_PRIORITY,
    val artifactPriority: List<String> = DEFAULT_ARTIFACT_PRIORITY,
    val avoidList: List<String> = DEFAULT_AVOID_LIST,
    val upgradeCards: List<NormRect> = DEFAULT_UPGRADE_CARDS,
    val magicCombinationButtonX: Float = 0.76f,
    val magicCombinationButtonY: Float = 0.14f,
    val chestConfirmButtonX: Float = 0.50f,
    val chestConfirmButtonY: Float = 0.84f,
    val ultimateConfirmButtonX: Float = 0.50f,
    val ultimateConfirmButtonY: Float = 0.82f,
    val gameOverConfirmButtonX: Float = 0.50f,
    val gameOverConfirmButtonY: Float = 0.84f,
    val mainMenuStartButtonX: Float = 0.50f,
    val mainMenuStartButtonY: Float = 0.82f
) {
    fun toJsonString(): String {
        val root = JSONObject()
        root.put("config_version", CURRENT_CONFIG_VERSION)
        root.put("target_package", targetPackage)
        root.put("target_map", targetMap)
        root.put("auto_select_target_map", autoSelectTargetMap)
        root.put("auto_select_subject_class", autoSelectSubjectClass)
        root.put("auto_launch_game", autoLaunchGame)
        root.put("pause_outside_game", pauseOutsideGame)
        root.put("movement_mode", movementMode)
        root.put("kiting_pattern", kitingPattern)
        root.put("joystick_style", joystickStyle)
        root.put("upgrade_strategy", upgradeStrategy)
        root.put("prioritize_cdr_crit_dmg", prioritizeCdrCritDmg)
        root.put("adaptive_hero_stats", adaptiveHeroStats)
        root.put("kiting_angular_speed", kitingAngularSpeed.toDouble())
        root.put("kiting_blend_weight", kitingBlendWeight.toDouble())
        root.put("joystick_anchor_x", joystickAnchorX.toDouble())
        root.put("joystick_anchor_y", joystickAnchorY.toDouble())
        root.put("joystick_radius_ratio", joystickRadiusRatio.toDouble())
        root.put("steering_smoothing", steeringSmoothing.toDouble())
        root.put("danger_radius_ratio", dangerRadiusRatio.toDouble())
        root.put("enemy_repulsion_weight", enemyRepulsionWeight.toDouble())
        root.put("bullet_repulsion_weight", bulletRepulsionWeight.toDouble())
        root.put("orb_attraction_weight", orbAttractionWeight.toDouble())
        root.put("chest_attraction_weight", chestAttractionWeight.toDouble())
        root.put("analysis_width", analysisWidth)
        root.put("loop_interval_ms", loopIntervalMs)
        root.put("auto_pick_upgrade", autoPickUpgrade)
        root.put("auto_restart", autoRestart)
        root.put("prefer_magic_combination", preferMagicCombination)
        root.put("auto_trigger_combination_button", autoTriggerCombinationButton)
        root.put("ultimate_enabled", ultimateEnabled)
        root.put("auto_detect_ultimate_from_screen", autoDetectUltimateFromScreen)
        root.put("subject", subject)
        root.put("class_name", className)
        root.put("preferred_ultimate", preferredUltimate)
        root.put("auto_prioritize_overmind_dem", autoPrioritizeOvermindDem)
        root.put("fallback_card_index", fallbackCardIndex)
        root.put("magic_priority", JSONArray(magicPriority))
        root.put("artifact_priority", JSONArray(artifactPriority))
        root.put("avoid_list", JSONArray(avoidList))
        return root.toString(2)
    }

    companion object {
        private const val PREFS_NAME = "ms_autobot_prefs"
        private const val KEY_CONFIG_JSON = "config_json"
        const val CURRENT_CONFIG_VERSION = 4

        // Prioritizes Cooldown Reduction (Fast Casting), CRIT Rate (Snipe), Damage (Intelligence) + top skills
        val DEFAULT_MAGIC_PRIORITY = listOf(
            "Fast Casting", "Snipe", "Intelligence", "Haste",
            "Electric Zone", "Spirit", "Flash Shock", "Blizzard", "Tsunami",
            "Satellite", "Cyclone", "Arcane Ray", "Magic Bolt", "Energy Bolt",
            "Incineration", "Frost Nova", "Lava Zone",
            "Vitality", "Explorer", "Concentration", "Arcane Effuse"
        )

        // Prioritizes CDR (Accelerator, Ouroboros, Black Cat), CRIT (Widowmaker, Joker, Ballista), Damage (Titan, Gaia, Magic Sword)
        val DEFAULT_ARTIFACT_PRIORITY = listOf(
            "Accelerator", "Ouroboros", "Black Cat",
            "Widowmaker", "Joker", "Ballista", "Radar", "Target",
            "Titan's Power", "Gaia", "Magic Sword", "Dragon's Heart",
            "List", "Cube", "Holy Chest", "Reaper's Scythe", "Merlin's Cloak",
            "DNA", "Uranium", "Executioner's Axe", "Spiderweb", "Clockwork", "Force Field"
        )

        val DEFAULT_AVOID_LIST = listOf("Cloaking")

        val DEFAULT_UPGRADE_CARDS = listOf(
            NormRect(0.10f, 0.24f, 0.90f, 0.41f),
            NormRect(0.10f, 0.43f, 0.90f, 0.60f),
            NormRect(0.10f, 0.62f, 0.90f, 0.79f)
        )

        fun migrateJoystickDefaults(
            savedVersion: Int,
            rawAnchorY: Float,
            rawRadiusRatio: Float
        ): Pair<Float, Float> {
            val def = BotConfig()
            val migratedAnchorY = if (savedVersion < 3 && rawAnchorY in 0.72f..0.76f) {
                def.joystickAnchorY
            } else {
                rawAnchorY
            }
            val migratedRadius = if (savedVersion < 3 && rawRadiusRatio in 0.155f..0.165f) {
                def.joystickRadiusRatio
            } else {
                rawRadiusRatio
            }
            return migratedAnchorY to migratedRadius
        }

        fun fromJsonString(jsonStr: String): BotConfig {
            val root = JSONObject(jsonStr)
            val def = BotConfig()
            val savedVer = root.optInt("config_version", 1)
            val rawAnchorY = root.optDouble("joystick_anchor_y", def.joystickAnchorY.toDouble()).toFloat()
            val rawRadius = root.optDouble("joystick_radius_ratio", def.joystickRadiusRatio.toDouble()).toFloat()
            val (migratedAnchorY, migratedRadius) = migrateJoystickDefaults(savedVer, rawAnchorY, rawRadius)

            // Auto-migrate v1.3's timid orb/kiting defaults to v1.4's purposeful Chest & Orb pursuit!
            val rawKitingBlend = root.optDouble("kiting_blend_weight", def.kitingBlendWeight.toDouble()).toFloat()
            val rawDangerR = root.optDouble("danger_radius_ratio", def.dangerRadiusRatio.toDouble()).toFloat()
            val rawOrbW = root.optDouble("orb_attraction_weight", def.orbAttractionWeight.toDouble()).toFloat()
            val kitingBlend = if (savedVer < CURRENT_CONFIG_VERSION && rawKitingBlend in 0.20f..0.25f) def.kitingBlendWeight else rawKitingBlend
            val dangerR = if (savedVer < CURRENT_CONFIG_VERSION && rawDangerR in 0.26f..0.28f) def.dangerRadiusRatio else rawDangerR
            val orbW = if (savedVer < CURRENT_CONFIG_VERSION && rawOrbW in 2.4f..2.8f) def.orbAttractionWeight else rawOrbW

            return BotConfig(
                targetPackage = root.optString("target_package", def.targetPackage),
                targetMap = root.optString("target_map", def.targetMap),
                autoSelectTargetMap = root.optBoolean("auto_select_target_map", def.autoSelectTargetMap),
                autoSelectSubjectClass = root.optBoolean("auto_select_subject_class", def.autoSelectSubjectClass),
                autoLaunchGame = root.optBoolean("auto_launch_game", def.autoLaunchGame),
                pauseOutsideGame = root.optBoolean("pause_outside_game", def.pauseOutsideGame),
                movementMode = root.optString("movement_mode", def.movementMode),
                kitingPattern = root.optString("kiting_pattern", def.kitingPattern),
                joystickStyle = root.optString("joystick_style", def.joystickStyle),
                upgradeStrategy = root.optString("upgrade_strategy", def.upgradeStrategy),
                prioritizeCdrCritDmg = root.optBoolean("prioritize_cdr_crit_dmg", def.prioritizeCdrCritDmg),
                adaptiveHeroStats = root.optBoolean("adaptive_hero_stats", def.adaptiveHeroStats),
                kitingAngularSpeed = root.optDouble("kiting_angular_speed", def.kitingAngularSpeed.toDouble()).toFloat(),
                kitingBlendWeight = kitingBlend,
                joystickAnchorX = root.optDouble("joystick_anchor_x", def.joystickAnchorX.toDouble()).toFloat(),
                joystickAnchorY = migratedAnchorY,
                joystickRadiusRatio = migratedRadius,
                steeringSmoothing = root.optDouble("steering_smoothing", def.steeringSmoothing.toDouble()).toFloat(),
                dangerRadiusRatio = dangerR,
                enemyRepulsionWeight = root.optDouble("enemy_repulsion_weight", def.enemyRepulsionWeight.toDouble()).toFloat(),
                bulletRepulsionWeight = root.optDouble("bullet_repulsion_weight", def.bulletRepulsionWeight.toDouble()).toFloat(),
                orbAttractionWeight = orbW,
                chestAttractionWeight = root.optDouble("chest_attraction_weight", def.chestAttractionWeight.toDouble()).toFloat(),
                analysisWidth = root.optInt("analysis_width", def.analysisWidth),
                loopIntervalMs = root.optLong("loop_interval_ms", def.loopIntervalMs),
                autoPickUpgrade = root.optBoolean("auto_pick_upgrade", def.autoPickUpgrade),
                autoRestart = root.optBoolean("auto_restart", def.autoRestart),
                preferMagicCombination = root.optBoolean("prefer_magic_combination", def.preferMagicCombination),
                autoTriggerCombinationButton = root.optBoolean("auto_trigger_combination_button", def.autoTriggerCombinationButton),
                ultimateEnabled = root.optBoolean("ultimate_enabled", def.ultimateEnabled),
                autoDetectUltimateFromScreen = root.optBoolean("auto_detect_ultimate_from_screen", def.autoDetectUltimateFromScreen),
                subject = root.optString("subject", def.subject),
                className = root.optString("class_name", def.className),
                preferredUltimate = root.optString("preferred_ultimate", def.preferredUltimate),
                autoPrioritizeOvermindDem = root.optBoolean("auto_prioritize_overmind_dem", def.autoPrioritizeOvermindDem),
                fallbackCardIndex = root.optInt("fallback_card_index", def.fallbackCardIndex),
                magicPriority = readStringList(root.optJSONArray("magic_priority"), def.magicPriority),
                artifactPriority = readStringList(root.optJSONArray("artifact_priority"), def.artifactPriority),
                avoidList = readStringList(root.optJSONArray("avoid_list"), def.avoidList)
            )
        }

        private fun readStringList(arr: JSONArray?, fallback: List<String>): List<String> {
            if (arr == null) return fallback
            val out = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val v = arr.optString(i).trim()
                if (v.isNotEmpty()) out.add(v)
            }
            return out
        }

        fun load(context: Context): BotConfig {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val saved = prefs.getString(KEY_CONFIG_JSON, null) ?: return BotConfig()
            return try {
                fromJsonString(saved)
            } catch (_: Exception) {
                BotConfig()
            }
        }

        fun save(context: Context, config: BotConfig) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(KEY_CONFIG_JSON, config.toJsonString()).apply()
        }
    }
}
