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
    val autoLaunchGame: Boolean = true,
    val pauseOutsideGame: Boolean = true,
    val movementMode: String = "hybrid", // hybrid | cv_only | kiting_only
    val kitingPattern: String = "circle", // circle | figure8
    val kitingAngularSpeed: Float = 0.85f,
    val kitingBlendWeight: Float = 0.30f,
    val playerCenterX: Float = 0.50f,
    val playerCenterY: Float = 0.50f,
    val joystickAnchorX: Float = 0.50f,
    val joystickAnchorY: Float = 0.84f,
    val joystickRadiusRatio: Float = 0.15f,
    val steeringSmoothing: Float = 0.65f,
    val dangerRadiusRatio: Float = 0.28f,
    val enemyRepulsionWeight: Float = 3.2f,
    val orbAttractionWeight: Float = 1.25f,
    val analysisWidth: Int = 360,
    val loopIntervalMs: Long = 95L,
    val hudTopMaskRatio: Float = 0.12f,
    val hudBottomMaskRatio: Float = 0.06f,
    val playerMaskRadiusRatio: Float = 0.085f,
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
        root.put("target_package", targetPackage)
        root.put("auto_launch_game", autoLaunchGame)
        root.put("pause_outside_game", pauseOutsideGame)
        root.put("movement_mode", movementMode)
        root.put("kiting_pattern", kitingPattern)
        root.put("kiting_angular_speed", kitingAngularSpeed.toDouble())
        root.put("kiting_blend_weight", kitingBlendWeight.toDouble())
        root.put("joystick_anchor_x", joystickAnchorX.toDouble())
        root.put("joystick_anchor_y", joystickAnchorY.toDouble())
        root.put("joystick_radius_ratio", joystickRadiusRatio.toDouble())
        root.put("steering_smoothing", steeringSmoothing.toDouble())
        root.put("danger_radius_ratio", dangerRadiusRatio.toDouble())
        root.put("enemy_repulsion_weight", enemyRepulsionWeight.toDouble())
        root.put("orb_attraction_weight", orbAttractionWeight.toDouble())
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

        val DEFAULT_MAGIC_PRIORITY = listOf(
            "Electric Zone", "Spirit", "Flash Shock", "Blizzard", "Tsunami",
            "Satellite", "Cyclone", "Arcane Ray", "Magic Bolt", "Energy Bolt",
            "Incineration", "Frost Nova", "Lava Zone", "Intelligence",
            "Fast Casting", "Haste", "Vitality", "Explorer", "Snipe",
            "Concentration", "Arcane Effuse"
        )

        val DEFAULT_ARTIFACT_PRIORITY = listOf(
            "Gaia", "Titan's Power", "Accelerator", "List", "Cube",
            "Holy Chest", "Reaper's Scythe", "Merlin's Cloak", "Magic Sword",
            "Ouroboros", "DNA", "Uranium", "Joker", "Ballista",
            "Executioner's Axe", "Spiderweb", "Clockwork", "Force Field"
        )

        val DEFAULT_AVOID_LIST = listOf("Cloaking", "Shield")

        val DEFAULT_UPGRADE_CARDS = listOf(
            NormRect(0.10f, 0.24f, 0.90f, 0.41f),
            NormRect(0.10f, 0.43f, 0.90f, 0.60f),
            NormRect(0.10f, 0.62f, 0.90f, 0.79f)
        )

        fun fromJsonString(jsonStr: String): BotConfig {
            val root = JSONObject(jsonStr)
            val def = BotConfig()
            return BotConfig(
                targetPackage = root.optString("target_package", def.targetPackage),
                autoLaunchGame = root.optBoolean("auto_launch_game", def.autoLaunchGame),
                pauseOutsideGame = root.optBoolean("pause_outside_game", def.pauseOutsideGame),
                movementMode = root.optString("movement_mode", def.movementMode),
                kitingPattern = root.optString("kiting_pattern", def.kitingPattern),
                kitingAngularSpeed = root.optDouble("kiting_angular_speed", def.kitingAngularSpeed.toDouble()).toFloat(),
                kitingBlendWeight = root.optDouble("kiting_blend_weight", def.kitingBlendWeight.toDouble()).toFloat(),
                joystickAnchorX = root.optDouble("joystick_anchor_x", def.joystickAnchorX.toDouble()).toFloat(),
                joystickAnchorY = root.optDouble("joystick_anchor_y", def.joystickAnchorY.toDouble()).toFloat(),
                joystickRadiusRatio = root.optDouble("joystick_radius_ratio", def.joystickRadiusRatio.toDouble()).toFloat(),
                steeringSmoothing = root.optDouble("steering_smoothing", def.steeringSmoothing.toDouble()).toFloat(),
                dangerRadiusRatio = root.optDouble("danger_radius_ratio", def.dangerRadiusRatio.toDouble()).toFloat(),
                enemyRepulsionWeight = root.optDouble("enemy_repulsion_weight", def.enemyRepulsionWeight.toDouble()).toFloat(),
                orbAttractionWeight = root.optDouble("orb_attraction_weight", def.orbAttractionWeight.toDouble()).toFloat(),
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
